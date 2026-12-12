package com.enterprise.aiops.orchestrator.web;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

@RestController
@RequestMapping("/api/v1/registry/services")
public class ServiceRepoRegistryController {

    private final JdbcTemplate jdbcTemplate;
    private final String hostSourceReposPrefix;
    private final String hostMcpPrefix;

    public ServiceRepoRegistryController(
            JdbcTemplate jdbcTemplate,
            @Value("${registry.host-source-repos-prefix:C:/Users/htota/source/repos}") String hostSourceReposPrefix,
            @Value("${registry.host-mcp-prefix:C:/Users/htota/mcp}") String hostMcpPrefix) {
        this.jdbcTemplate = jdbcTemplate;
        this.hostSourceReposPrefix = normalizeSlash(hostSourceReposPrefix);
        this.hostMcpPrefix = normalizeSlash(hostMcpPrefix);
    }

    public record ServiceRegistrationRequest(
            String serviceName,
            String hostRepoPath,
            String language,
            String buildTool,
            String verifierPath,
            String transformerPath
    ) {}

    @PostConstruct
    public void ensureTableExists() {
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS public.service_repo_registry (
                service_name      VARCHAR(128) PRIMARY KEY,
                language          VARCHAR(32)  NOT NULL DEFAULT 'auto',
                build_tool        VARCHAR(32)  NOT NULL DEFAULT 'auto',
                host_repo_path    TEXT         NOT NULL,
                verifier_path     TEXT         NOT NULL,
                transformer_path  TEXT         NOT NULL,
                active            BOOLEAN      NOT NULL DEFAULT TRUE,
                created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
            )
            """);
    }

    @GetMapping
    public List<Map<String, Object>> listServices() {
        return jdbcTemplate.queryForList("""
            SELECT service_name, language, build_tool, host_repo_path, verifier_path, transformer_path, active, created_at, updated_at
              FROM public.service_repo_registry
             ORDER BY service_name ASC
            """);
    }

    @GetMapping("/{serviceName}")
    public ResponseEntity<Map<String, Object>> getService(@PathVariable String serviceName) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
            SELECT service_name, language, build_tool, host_repo_path, verifier_path, transformer_path, active, created_at, updated_at
              FROM public.service_repo_registry
             WHERE service_name = ?
            """, serviceName);
        if (rows.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(rows.get(0));
    }
    @PostMapping
    public ResponseEntity<Map<String, Object>> registerService(@RequestBody ServiceRegistrationRequest req) {
        if (req == null || isBlank(req.serviceName()) || isBlank(req.hostRepoPath())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "serviceName and hostRepoPath are required");
        }
        String serviceName = req.serviceName().trim();
        String normHost = normalizeSlash(req.hostRepoPath().trim());

        String verifierPath = !isBlank(req.verifierPath())
                ? req.verifierPath().trim()
                : translateToContainerPath(normHost, "/workspaces");
        String transformerPath = !isBlank(req.transformerPath())
                ? req.transformerPath().trim()
                : translateToContainerPath(normHost, "/repos");

        Path resolvedDir = Path.of(verifierPath).toAbsolutePath().normalize();
        if (!Files.isDirectory(resolvedDir)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Repository directory not found inside mounted workspace roots: " + verifierPath + " (from hostRepoPath=" + req.hostRepoPath() + ")"
            );
        }

        String[] detected = detectStack(resolvedDir, req.language(), req.buildTool());
        String language = detected[0];
        String buildTool = detected[1];

        jdbcTemplate.update("""
            INSERT INTO public.service_repo_registry
                (service_name, language, build_tool, host_repo_path, verifier_path, transformer_path, active, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, TRUE, NOW())
            ON CONFLICT (service_name) DO UPDATE SET
                language = EXCLUDED.language,
                build_tool = EXCLUDED.build_tool,
                host_repo_path = EXCLUDED.host_repo_path,
                verifier_path = EXCLUDED.verifier_path,
                transformer_path = EXCLUDED.transformer_path,
                active = TRUE,
                updated_at = NOW()
            """, serviceName, language, buildTool, req.hostRepoPath().trim(), verifierPath, transformerPath);

        return getService(serviceName);
    }

    @DeleteMapping("/{serviceName}")
    public ResponseEntity<Map<String, Object>> deactivateService(@PathVariable String serviceName) {
        int updated = jdbcTemplate.update(
                "UPDATE public.service_repo_registry SET active = FALSE, updated_at = NOW() WHERE service_name = ?",
                serviceName
        );
        if (updated == 0) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(Map.of("serviceName", serviceName, "active", false));
    }

    private String translateToContainerPath(String normHostPath, String rootPrefix) {
        String lowerHost = normHostPath.toLowerCase();
        String lowerSource = hostSourceReposPrefix.toLowerCase();
        String lowerMcp = hostMcpPrefix.toLowerCase();

        if (lowerHost.equals(lowerSource) || lowerHost.startsWith(lowerSource + "/")) {
            String rel = normHostPath.substring(hostSourceReposPrefix.length());
            return rootPrefix + "/source-repos" + rel;
        }
        if (lowerHost.equals(lowerMcp) || lowerHost.startsWith(lowerMcp + "/")) {
            String rel = normHostPath.substring(hostMcpPrefix.length());
            return rootPrefix + rel;
        }
        throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "hostRepoPath must reside under '" + hostSourceReposPrefix + "' or '" + hostMcpPrefix + "' unless explicit verifierPath/transformerPath are supplied"
        );
    }

    private String[] detectStack(Path dir, String requestedLang, String requestedTool) {
        String lang = isBlank(requestedLang) || "auto".equalsIgnoreCase(requestedLang) ? null : requestedLang.trim().toLowerCase();
        String tool = isBlank(requestedTool) || "auto".equalsIgnoreCase(requestedTool) ? null : requestedTool.trim().toLowerCase();
        if (lang != null && tool != null) {
            return new String[]{lang, tool};
        }
        try (Stream<Path> files = Files.list(dir)) {
            List<String> names = files.filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString().toLowerCase())
                    .toList();
            if (names.stream().anyMatch(n -> n.endsWith(".csproj") || n.endsWith(".sln") || n.endsWith(".slnx"))) {
                return new String[]{lang != null ? lang : "csharp", tool != null ? tool : "dotnet"};
            }
            if (names.contains("pom.xml")) {
                return new String[]{lang != null ? lang : "java", tool != null ? tool : "maven"};
            }
            if (names.contains("build.gradle") || names.contains("build.gradle.kts")) {
                return new String[]{lang != null ? lang : "java", tool != null ? tool : "gradle"};
            }
            if (names.contains("pyproject.toml") || names.contains("requirements.txt")) {
                return new String[]{lang != null ? lang : "python", tool != null ? tool : "pytest"};
            }
        } catch (IOException ignored) {}
        return new String[]{lang != null ? lang : "unknown", tool != null ? tool : "unknown"};
    }

    private static String normalizeSlash(String p) {
        return p.replace('\\', '/').replaceAll("/+$", "");
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}