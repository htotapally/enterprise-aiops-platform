package com.enterprise.aiops.planner.service;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.TypeDeclaration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

@Service
public class RepoBlueprintScanner {

    private final List<Path> allowedRoots;
    private final JdbcTemplate jdbcTemplate;

    public RepoBlueprintScanner(
            @Value("${planner.allowed-roots:/repos,/workspaces,/tmp}") String rootsCsv,
            JdbcTemplate jdbcTemplate) {
        this.allowedRoots = Arrays.stream(rootsCsv.split(","))
                .map(String::trim).filter(s -> !s.isEmpty())
                .map(s -> Path.of(s).toAbsolutePath().normalize()).toList();
        this.jdbcTemplate = jdbcTemplate;
    }

    public record RepoBlueprint(
            Path repoPath,
            boolean isDotnet,
            String basePackage,
            String basePackagePath,
            String projectDescriptor,
            String conventions,
            String archUnitRules,
            List<String> existingMainFiles,
            List<String> existingTestFiles,
            String sourceCodeContext,
            String canonicalImportsSummary
    ) {}

    public RepoBlueprint scan(String repoDir) throws IOException {
        Path repoPath = Path.of(repoDir).toAbsolutePath().normalize();
        boolean allowed = allowedRoots.stream().anyMatch(repoPath::startsWith);
        if (!allowed || !Files.isDirectory(repoPath)) {
            throw new IllegalArgumentException("Repository path not allowed or does not exist: " + repoDir);
        }

        String conventions = firstNonBlank(
                readIfExists(repoPath.resolve(".aider.conventions.md"), 4000),
                readIfExists(repoPath.resolve("CONVENTIONS.md"), 4000)
        );

        Path dotnetProj = findDotnetProjectFile(repoPath);
        if (dotnetProj != null) {
            return scanDotnetRepo(repoPath, dotnetProj, conventions);
        }

        String pomXml = readIfExists(repoPath.resolve("pom.xml"), 5000);
        List<String> mainFiles = listJavaFiles(repoPath, "src/main/java");
        List<String> testFiles = listJavaFiles(repoPath, "src/test/java");
        String basePackage = detectBasePackage(repoPath, mainFiles);
        String basePackagePath = basePackage.replace('.', '/');

        StringBuilder archRules = new StringBuilder();
        for (String tf : testFiles) {
            if (tf.contains("Architecture") || tf.contains("Guardrail") || tf.contains("ArchUnit")) {
                archRules.append("=== ").append(tf).append(" ===\n")
                        .append(readIfExists(repoPath.resolve(tf), 6000)).append("\n\n");
            }
        }

        StringBuilder sourceDump = new StringBuilder();
        for (String mf : mainFiles) {
            String content = readIfExists(repoPath.resolve(mf), 4000);
            sourceDump.append("=== ").append(mf).append(" (").append(extractTypeSummary(content)).append(") ===\n")
                    .append(content).append("\n\n");
        }

        return new RepoBlueprint(repoPath, false, basePackage, basePackagePath, pomXml, conventions,
                archRules.toString(), mainFiles, testFiles, sourceDump.toString(), loadCanonicalImportsSummary());
    }

    private RepoBlueprint scanDotnetRepo(Path repoPath, Path dotnetProj, String conventions) throws IOException {
        String csprojXml = readIfExists(dotnetProj, 5000);
        List<String> csFiles = listCSharpFiles(repoPath);
        List<String> mainFiles = csFiles.stream().filter(f -> !f.toLowerCase().contains("test")).toList();
        List<String> testFiles = csFiles.stream().filter(f -> f.toLowerCase().contains("test")).toList();

        StringBuilder sourceDump = new StringBuilder();
        int included = 0;
        for (String cf : mainFiles) {
            boolean highPriority = cf.equalsIgnoreCase("Program.cs")
                    || cf.startsWith("Infrastructure/")
                    || cf.startsWith("Endpoints/")
                    || cf.startsWith("Security/");
            if (!highPriority && included >= 12) continue;
            String content = readIfExists(repoPath.resolve(cf), cf.equalsIgnoreCase("Program.cs") ? 12000 : 4000);
            sourceDump.append("=== ").append(cf).append(" ===\n").append(content).append("\n\n");
            included++;
        }

        return new RepoBlueprint(repoPath, true, "cdotweb", "", csprojXml, conventions,
                "", mainFiles, testFiles, sourceDump.toString(), "");
    }

    private Path findDotnetProjectFile(Path repoPath) throws IOException {
        try (Stream<Path> s = Files.list(repoPath)) {
            return s.filter(Files::isRegularFile).filter(p -> {
                String n = p.getFileName().toString().toLowerCase();
                return n.endsWith(".csproj") || n.endsWith(".sln") || n.endsWith(".slnx");
            }).findFirst().orElse(null);
        }
    }

    private List<String> listCSharpFiles(Path repoPath) throws IOException {
        try (Stream<Path> stream = Files.walk(repoPath)) {
            return stream.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".cs"))
                    .map(p -> repoPath.relativize(p).toString().replace('\\', '/'))
                    .filter(rel -> !rel.startsWith("bin/") && !rel.startsWith("obj/") && !rel.contains("/bin/") && !rel.contains("/obj/"))
                    .sorted(Comparator.comparing((String f) -> !f.equalsIgnoreCase("Program.cs")).thenComparing(String::compareTo))
                    .toList();
        }
    }

    private List<String> listJavaFiles(Path repoPath, String rootRel) throws IOException {
        Path root = repoPath.resolve(rootRel);
        if (!Files.isDirectory(root)) return List.of();
        try (Stream<Path> stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".java"))
                    .sorted(Comparator.comparing(Path::toString))
                    .map(p -> repoPath.relativize(p).toString().replace('\\', '/')).toList();
        }
    }

    private String detectBasePackage(Path repoPath, List<String> mainFiles) {
        String commonPkg = null;
        for (String rel : mainFiles) {
            try {
                CompilationUnit cu = StaticJavaParser.parse(repoPath.resolve(rel));
                String pkg = cu.getPackageDeclaration().map(pd -> pd.getName().asString()).orElse(null);
                if (pkg == null) continue;
                if (commonPkg == null) commonPkg = pkg;
                else while (!pkg.equals(commonPkg) && !pkg.startsWith(commonPkg + ".")) {
                    int lastDot = commonPkg.lastIndexOf('.');
                    if (lastDot < 0) break;
                    commonPkg = commonPkg.substring(0, lastDot);
                }
            } catch (Exception ignored) {}
        }
        return commonPkg != null ? commonPkg : "com.example.demo";
    }

    private String extractTypeSummary(String javaSource) {
        try {
            CompilationUnit cu = StaticJavaParser.parse(javaSource);
            List<String> types = new ArrayList<>();
            for (TypeDeclaration<?> td : cu.getTypes()) types.add(td.getNameAsString());
            return String.join(", ", types);
        } catch (Exception e) { return "unparsed"; }
    }

    private String loadCanonicalImportsSummary() {
        try {
            List<String> rows = jdbcTemplate.query(
                    "SELECT symbol_name, canonical_import FROM ast_canonical_imports ORDER BY symbol_name LIMIT 50",
                    (rs, rowNum) -> "- `" + rs.getString("symbol_name") + "`: `" + rs.getString("canonical_import") + "`"
            );
            return String.join("\n", rows);
        } catch (Exception e) { return ""; }
    }

    private String readIfExists(Path p, int maxChars) throws IOException {
        if (!Files.isRegularFile(p)) return "";
        String raw = Files.readString(p, StandardCharsets.UTF_8);
        return raw.length() > maxChars ? raw.substring(0, maxChars) + "\n...[truncated]" : raw;
    }

    private String firstNonBlank(String... values) {
        for (String v : values) if (v != null && !v.isBlank()) return v;
        return "";
    }
}