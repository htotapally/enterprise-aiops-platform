package com.enterprise.aiops.verifier.service;

import com.enterprise.aiops.contracts.build.*;
import com.enterprise.aiops.contracts.build.BuildVerificationRequest.VerificationGoal;
import io.micrometer.observation.annotation.Observed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

@Service
public class MavenExecutionService implements BuildVerificationPort {

    private static final Logger log = LoggerFactory.getLogger(MavenExecutionService.class);
    private enum BuildTool { MAVEN, DOTNET }

    private final MavenOutputParser outputParser;
    private final DotnetOutputParser dotnetOutputParser;
    private final List<Path> allowedRoots;
    private final int maxTailLines;
    private final ConcurrentHashMap<Path, ReentrantLock> workspaceLocks = new ConcurrentHashMap<>();

    public MavenExecutionService(
            MavenOutputParser outputParser,
            DotnetOutputParser dotnetOutputParser,
            @Value("${verifier.allowed-workspace-roots:/workspaces,/tmp}") String allowedRootsCsv,
            @Value("${verifier.max-tail-lines:80}") int maxTailLines) {
        this.outputParser = outputParser;
        this.dotnetOutputParser = dotnetOutputParser;
        this.allowedRoots = Arrays.stream(allowedRootsCsv.split(","))
            .map(String::trim).filter(s -> !s.isEmpty())
            .map(s -> Path.of(s).toAbsolutePath().normalize()).toList();
        this.maxTailLines = maxTailLines;
    }

    @Override
    @Observed(name = "maven-build-verifier", contextualName = "build-process-runner")
    public BuildVerificationResult verify(BuildVerificationRequest request) {
        Instant start = Instant.now();
        Path workspace = validateWorkspace(request.workspacePath());
        BuildTool tool = detectBuildTool(workspace);
        ReentrantLock lock = workspaceLocks.computeIfAbsent(workspace, k -> new ReentrantLock());
        lock.lock();
        try {
            List<String> command = (tool == BuildTool.DOTNET)
                ? buildDotnetCommand(workspace, request)
                : buildMavenCommand(workspace, request);
            log.info("Running {} verification in {}: {}", tool, workspace, String.join(" ", command));

            ProcessBuilder pb = new ProcessBuilder(command).directory(workspace.toFile()).redirectErrorStream(true);
            if (!request.envVars().isEmpty()) pb.environment().putAll(request.envVars());

            Process process = pb.start();
            List<String> outputLines = new ArrayList<>();
            Thread reader = Thread.ofVirtual().start(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        synchronized (outputLines) { outputLines.add(line); }
                    }
                } catch (Exception e) { log.warn("Stream reader interrupted: {}", e.getMessage()); }
            });

            if (!process.waitFor(request.timeoutSeconds(), TimeUnit.SECONDS)) {
                process.destroyForcibly();
                reader.join(1000);
                return new BuildVerificationResult(false, request.goal(), Duration.between(start, Instant.now()).toMillis(),
                    -1, List.of(), List.of(new TestFailureDetail(tool + "Process", "timeout", "TimeoutException",
                    tool + " build exceeded timeout of " + request.timeoutSeconds() + "s", "")), tailLines(outputLines));
            }

            reader.join(2000);
            int exitCode = process.exitValue();
            long elapsed = Duration.between(start, Instant.now()).toMillis();
            List<CompilerDiagnostic> errors = (tool == BuildTool.DOTNET)
                ? dotnetOutputParser.parseCompilerErrors(outputLines)
                : outputParser.parseCompilerErrors(outputLines);
            List<TestFailureDetail> failures = (tool == BuildTool.DOTNET || request.goal() == VerificationGoal.COMPILE)
                ? List.of() : outputParser.parseSurefireReports(workspace);

            boolean success = (exitCode == 0) && errors.isEmpty() && failures.isEmpty();
            return new BuildVerificationResult(success, request.goal(), elapsed, exitCode, errors, failures, success ? "" : tailLines(outputLines));
        } catch (Exception e) {
            return new BuildVerificationResult(false, request.goal(), Duration.between(start, Instant.now()).toMillis(),
                -1, List.of(), List.of(new TestFailureDetail("BuildExecutionService", "verify", e.getClass().getSimpleName(), e.getMessage(), "")), "");
        } finally {
            lock.unlock();
        }
    }

    private Path validateWorkspace(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) throw new IllegalArgumentException("workspacePath must not be blank");
        Path resolved = Path.of(rawPath).toAbsolutePath().normalize();
        if (allowedRoots.stream().noneMatch(resolved::startsWith)) throw new SecurityException("Workspace path outside allowed roots: " + resolved);
        if (!Files.isDirectory(resolved)) throw new IllegalArgumentException("Workspace directory does not exist: " + resolved);
        detectBuildTool(resolved);
        return resolved;
    }

    private BuildTool detectBuildTool(Path workspace) {
        if (hasFileWithSuffix(workspace, ".csproj", ".sln", ".slnx")) return BuildTool.DOTNET;
        if (Files.isRegularFile(workspace.resolve("pom.xml"))) return BuildTool.MAVEN;
        throw new IllegalArgumentException("No supported build descriptor (pom.xml, *.csproj, *.sln) found in workspace: " + workspace);
    }

    private boolean hasFileWithSuffix(Path dir, String... suffixes) {
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.filter(Files::isRegularFile).anyMatch(p -> {
                String name = p.getFileName().toString().toLowerCase();
                for (String s : suffixes) if (name.endsWith(s)) return true;
                return false;
            });
        } catch (IOException e) { return false; }
    }

    private List<String> buildDotnetCommand(Path workspace, BuildVerificationRequest request) {
        boolean runTests = request.goal() != VerificationGoal.COMPILE && request.goal() != VerificationGoal.ARCHUNIT_ONLY && hasDotnetTests(workspace);
        String artifactsDir = "/tmp/dotnet-artifacts/" + Math.abs(workspace.toString().hashCode());
        return List.of("dotnet", runTests ? "test" : "build", "--nologo", "-v:minimal", "-m:1", "--artifacts-path", artifactsDir);
    }

    private boolean hasDotnetTests(Path workspace) {
        try (Stream<Path> entries = Files.list(workspace)) {
            return entries.filter(Files::isRegularFile).anyMatch(p -> {
                String n = p.getFileName().toString().toLowerCase();
                return n.endsWith(".csproj") && n.contains("test");
            });
        } catch (IOException e) { return false; }
    }

    private List<String> buildMavenCommand(Path workspace, BuildVerificationRequest request) {
        List<String> cmd = new ArrayList<>(List.of("mvn", "-B"));
        switch (request.goal()) {
            case COMPILE -> cmd.add("test-compile");
            case ARCHUNIT_ONLY -> cmd.addAll(List.of("test", "-Dtest=*Architecture*Test", "-DfailIfNoTests=false"));
            case TEST -> { cmd.add("test"); if (!request.testFilters().isEmpty()) cmd.add("-Dtest=" + String.join(",", request.testFilters())); }
            case VERIFY -> { cmd.add("verify"); if (!request.testFilters().isEmpty()) cmd.add("-Dtest=" + String.join(",", request.testFilters())); }
        }
        return cmd;
    }

    private String tailLines(List<String> lines) {
        return String.join("\n", lines.subList(Math.max(0, lines.size() - maxTailLines), lines.size()));
    }
}