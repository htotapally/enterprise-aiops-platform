package com.enterprise.aiops.verifier.service;

import com.enterprise.aiops.contracts.build.BuildVerificationPort;
import com.enterprise.aiops.contracts.build.BuildVerificationRequest;
import com.enterprise.aiops.contracts.build.BuildVerificationRequest.VerificationGoal;
import com.enterprise.aiops.contracts.build.BuildVerificationResult;
import com.enterprise.aiops.contracts.build.CompilerDiagnostic;
import com.enterprise.aiops.contracts.build.TestFailureDetail;
import io.micrometer.observation.annotation.Observed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

@Service
public class MavenExecutionService implements BuildVerificationPort {

    private static final Logger log = LoggerFactory.getLogger(MavenExecutionService.class);

    private final MavenOutputParser outputParser;
    private final List<Path> allowedRoots;
    private final int maxTailLines;
    private final ConcurrentHashMap<Path, ReentrantLock> workspaceLocks = new ConcurrentHashMap<>();

    public MavenExecutionService(
            MavenOutputParser outputParser,
            @Value("${verifier.allowed-workspace-roots:/workspaces,/tmp}") String allowedRootsCsv,
            @Value("${verifier.max-tail-lines:80}") int maxTailLines) {
        this.outputParser = outputParser;
        this.allowedRoots = java.util.Arrays.stream(allowedRootsCsv.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .map(s -> Path.of(s).toAbsolutePath().normalize())
            .toList();
        this.maxTailLines = maxTailLines;
    }


    @Override
    @Observed(name = "maven-build-verifier", contextualName = "maven-process-runner")
    public BuildVerificationResult verify(BuildVerificationRequest request) {
        Instant start = Instant.now();
        Path workspace = validateWorkspace(request.workspacePath());
        ReentrantLock lock = workspaceLocks.computeIfAbsent(workspace, k -> new ReentrantLock());

        lock.lock();
        try {
            List<String> command = buildMavenCommand(workspace, request);
            log.info("Running Maven verification in {}: {}", workspace, String.join(" ", command));

            ProcessBuilder pb = new ProcessBuilder(command)
                .directory(workspace.toFile())
                .redirectErrorStream(true);

            if (!request.envVars().isEmpty()) {
                pb.environment().putAll(request.envVars());
            }

            Process process = pb.start();
            List<String> outputLines = new ArrayList<>();

            Thread readerThread = Thread.ofVirtual().start(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        synchronized (outputLines) {
                            outputLines.add(line);
                        }
                    }
                } catch (Exception e) {
                    log.warn("Stream reader interrupted: {}", e.getMessage());
                }
            });

            boolean finished = process.waitFor(request.timeoutSeconds(), TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                readerThread.join(1000);
                long elapsed = Duration.between(start, Instant.now()).toMillis();
                return new BuildVerificationResult(
                    false,
                    request.goal(),
                    elapsed,
                    -1,
                    List.of(),
                    List.of(new TestFailureDetail(
                        "MavenProcess", "timeout", "TimeoutException",
                        "Maven build exceeded timeout of " + request.timeoutSeconds() + "s", ""
                    )),
                    tailLines(outputLines)
                );
            }

            readerThread.join(2000);
            int exitCode = process.exitValue();
            long elapsed = Duration.between(start, Instant.now()).toMillis();

            List<CompilerDiagnostic> compilerErrors = outputParser.parseCompilerErrors(outputLines);
            List<TestFailureDetail> testFailures = (request.goal() == VerificationGoal.COMPILE)
                ? List.of()
                : outputParser.parseSurefireReports(workspace);

            boolean success = (exitCode == 0) && compilerErrors.isEmpty() && testFailures.isEmpty();

            return new BuildVerificationResult(
                success,
                request.goal(),
                elapsed,
                exitCode,
                compilerErrors,
                testFailures,
                success ? "" : tailLines(outputLines)
            );
        } catch (Exception e) {
            long elapsed = Duration.between(start, Instant.now()).toMillis();
            return new BuildVerificationResult(
                false,
                request.goal(),
                elapsed,
                -1,
                List.of(),
                List.of(new TestFailureDetail(
                    "MavenExecutionService", "verify", e.getClass().getSimpleName(), e.getMessage(), ""
                )),
                ""
            );
        } finally {
            lock.unlock();
        }
    }

    private Path validateWorkspace(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new IllegalArgumentException("workspacePath must not be blank");
        }
        Path resolved = Path.of(rawPath).toAbsolutePath().normalize();
        boolean allowed = allowedRoots.stream().anyMatch(resolved::startsWith);
        if (!allowed) {
            throw new SecurityException("Workspace path outside allowed roots: " + resolved);
        }
        if (!Files.isRegularFile(resolved.resolve("pom.xml"))) {
            throw new IllegalArgumentException("No pom.xml found in workspace: " + resolved);
        }
        return resolved;
    }

    private List<String> buildMavenCommand(Path workspace, BuildVerificationRequest request) {
        List<String> cmd = new ArrayList<>();
        // Always use container-installed Maven (avoids Windows CRLF issues in repo ./mvnw scripts)
        cmd.add("mvn");
        cmd.add("-B");

        switch (request.goal()) {
            case COMPILE -> cmd.add("test-compile");
            case ARCHUNIT_ONLY -> {
                cmd.add("test");
                cmd.add("-Dtest=*Architecture*Test");
                cmd.add("-DfailIfNoTests=false");
            }
            case TEST -> {
                cmd.add("test");
                if (!request.testFilters().isEmpty()) {
                    cmd.add("-Dtest=" + String.join(",", request.testFilters()));
                }
            }
            case VERIFY -> {
                cmd.add("verify");
                if (!request.testFilters().isEmpty()) {
                    cmd.add("-Dtest=" + String.join(",", request.testFilters()));
                }
            }
        }
        return cmd;
    }

    private String tailLines(List<String> lines) {
        int start = Math.max(0, lines.size() - maxTailLines);
        return String.join("\n", lines.subList(start, lines.size()));
    }
}
