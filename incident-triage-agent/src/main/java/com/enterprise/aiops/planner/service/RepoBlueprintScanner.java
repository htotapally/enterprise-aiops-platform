// incident-triage-agent/src/main/java/com/enterprise/aiops/planner/service/RepoBlueprintScanner.java
package com.enterprise.aiops.planner.service;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.TypeDeclaration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

@Service
public class RepoBlueprintScanner {

    private final List<Path> allowedRoots;
    private final JdbcTemplate jdbcTemplate;

    public RepoBlueprintScanner(
            @Value("${planner.allowed-roots:/repos,/workspaces,/tmp}") String rootsCsv,
            JdbcTemplate jdbcTemplate) {
        this.allowedRoots = Arrays.stream(rootsCsv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(s -> Path.of(s).toAbsolutePath().normalize())
                .toList();
        this.jdbcTemplate = jdbcTemplate;
    }

    public record RepoBlueprint(
            Path repoPath,
            String basePackage,
            String basePackagePath,
            String pomXml,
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

        String pomXml = readIfExists(repoPath.resolve("pom.xml"), 5000);
        String conventions = firstNonBlank(
                readIfExists(repoPath.resolve(".aider.conventions.md"), 4000),
                readIfExists(repoPath.resolve("CONVENTIONS.md"), 4000)
        );

        List<String> mainFiles = listJavaFiles(repoPath, "src/main/java");
        List<String> testFiles = listJavaFiles(repoPath, "src/test/java");

        String basePackage = detectBasePackage(repoPath, mainFiles);
        String basePackagePath = basePackage.replace('.', '/');

        StringBuilder archRules = new StringBuilder();
        for (String tf : testFiles) {
            if (tf.contains("Architecture") || tf.contains("Guardrail") || tf.contains("ArchUnit")) {
                archRules.append("=== ").append(tf).append(" ===\n")
                        .append(readIfExists(repoPath.resolve(tf), 6000))
                        .append("\n\n");
            }
        }

        StringBuilder sourceDump = new StringBuilder();
        for (String mf : mainFiles) {
            Path full = repoPath.resolve(mf);
            String content = readIfExists(full, 4000);
            String signatureHeader = extractTypeSummary(content);
            sourceDump.append("=== ").append(mf).append(" (").append(signatureHeader).append(") ===\n")
                    .append(content)
                    .append("\n\n");
        }

        String canonicalImports = loadCanonicalImportsSummary();

        return new RepoBlueprint(
                repoPath,
                basePackage,
                basePackagePath,
                pomXml,
                conventions,
                archRules.toString(),
                mainFiles,
                testFiles,
                sourceDump.toString(),
                canonicalImports
        );
    }

    private List<String> listJavaFiles(Path repoPath, String rootRel) throws IOException {
        Path root = repoPath.resolve(rootRel);
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(root)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .sorted(Comparator.comparing(Path::toString))
                    .map(p -> repoPath.relativize(p).toString().replace('\\', '/'))
                    .toList();
        }
    }

    private String detectBasePackage(Path repoPath, List<String> mainFiles) {
        String commonPkg = null;
        for (String rel : mainFiles) {
            try {
                CompilationUnit cu = StaticJavaParser.parse(repoPath.resolve(rel));
                String pkg = cu.getPackageDeclaration()
                        .map(pd -> pd.getName().asString())
                        .orElse(null);
                if (pkg == null) continue;
                if (commonPkg == null) {
                    commonPkg = pkg;
                } else {
                    while (!pkg.equals(commonPkg) && !pkg.startsWith(commonPkg + ".")) {
                        int lastDot = commonPkg.lastIndexOf('.');
                        if (lastDot < 0) break;
                        commonPkg = commonPkg.substring(0, lastDot);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return commonPkg != null ? commonPkg : "com.example.demo";
    }

    private String extractTypeSummary(String javaSource) {
        try {
            CompilationUnit cu = StaticJavaParser.parse(javaSource);
            List<String> types = new ArrayList<>();
            for (TypeDeclaration<?> td : cu.getTypes()) {
                types.add(td.getNameAsString());
            }
            return String.join(", ", types);
        } catch (Exception e) {
            return "unparsed";
        }
    }

    private String loadCanonicalImportsSummary() {
        try {
            List<String> rows = jdbcTemplate.query(
                    "SELECT symbol_name, canonical_import FROM ast_canonical_imports ORDER BY symbol_name LIMIT 50",
                    (rs, rowNum) -> "- `" + rs.getString("symbol_name") + "`: `" + rs.getString("canonical_import") + "`"
            );
            return String.join("\n", rows);
        } catch (Exception e) {
            return "";
        }
    }

    private String readIfExists(Path p, int maxChars) throws IOException {
        if (!Files.isRegularFile(p)) {
            return "";
        }
        String raw = Files.readString(p, StandardCharsets.UTF_8);
        return raw.length() > maxChars ? raw.substring(0, maxChars) + "\n...[truncated]" : raw;
    }

    private String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v;
        }
        return "";
    }
}
