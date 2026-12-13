package com.enterprise.aiops.testsynth.service;

import com.enterprise.aiops.testsynth.config.TestSynthesisProperties;
import com.enterprise.aiops.testsynth.model.ClassAnalysisBlueprint;
import com.enterprise.aiops.testsynth.model.TestSynthesisModels.GeneratedTestFile;
import com.enterprise.aiops.testsynth.model.TestSynthesisModels.TestSynthesisRequest;
import com.enterprise.aiops.testsynth.model.TestSynthesisModels.TestSynthesisResponse;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class TestSynthesisOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(TestSynthesisOrchestrator.class);

    private final TargetClassAnalyzer classAnalyzer;
    private final BlueprintCatalogRepository catalogRepository;
    private final TestSynthesisProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public TestSynthesisOrchestrator(
            TargetClassAnalyzer classAnalyzer,
            BlueprintCatalogRepository catalogRepository,
            TestSynthesisProperties properties,
            ObjectMapper objectMapper,
            RestClient.Builder restClientBuilder) {
        this.classAnalyzer = classAnalyzer;
        this.catalogRepository = catalogRepository;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.restClient = restClientBuilder.build();
    }

    public TestSynthesisResponse synthesizeTests(TestSynthesisRequest request, String bearerToken) throws IOException {
        Path repoRoot = resolveAndValidateRepoRoot(request, bearerToken);
        Path targetFile = repoRoot.resolve(request.targetClassPath()).normalize();

        if (!targetFile.startsWith(repoRoot) || !Files.isRegularFile(targetFile)) {
            throw new IllegalArgumentException("Invalid or missing target class file: " + request.targetClassPath());
        }

        ClassAnalysisBlueprint analysis = classAnalyzer.analyzeFile(targetFile, request.targetClassPath());
        log.info("Analyzed {} (constructors={}, methods={}, infra={})",
                analysis.fullyQualifiedName(),
                analysis.constructors().size(),
                analysis.testableMethods().size(),
                analysis.detectedInfrastructure());

        String rulesBlock = catalogRepository.renderActiveRulesBlock(request.profile());
        String blueprintSection = catalogRepository.renderBlueprintPromptSection("java-spring");

        String prompt = buildSynthesisPrompt(analysis, rulesBlock, blueprintSection);
        List<GeneratedTestFile> generatedFiles = invokeBifrostSynthesis(prompt);

        if (!request.dryRun()) {
            writeGeneratedFiles(repoRoot, generatedFiles);
        }

        Map<String, Object> verification = Map.of("skipped", true);
        if (!request.dryRun() && request.runVerification()) {
            verification = verifyWithBuildService(repoRoot, bearerToken);
        }

        List<String> infraLabels = analysis.detectedInfrastructure().stream()
                .map(Enum::name)
                .toList();

        return new TestSynthesisResponse(
                request.dryRun() ? "DRY_RUN_GENERATED" : "SYNTHESIZED",
                request.serviceName(),
                analysis.fullyQualifiedName(),
                infraLabels,
                generatedFiles,
                verification
        );
    }

    private Path resolveAndValidateRepoRoot(TestSynthesisRequest request, String bearerToken) {
        String rawPath = Optional.ofNullable(request.repoRootOverride())
                .filter(s -> !s.isBlank())
                .orElseGet(() -> lookupServicePathFromRegistry(request.serviceName(), bearerToken));

        Path resolved = Path.of(rawPath).toAbsolutePath().normalize();
        boolean allowed = properties.allowedRoots().stream()
                .map(root -> Path.of(root).toAbsolutePath().normalize())
                .anyMatch(resolved::startsWith);

        if (!allowed) {
            throw new SecurityException("Repository path '" + resolved + "' is outside allowed roots: " + properties.allowedRoots());
        }
        return resolved;
    }

    private String lookupServicePathFromRegistry(String serviceName, String bearerToken) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("Either serviceName or repoRootOverride must be provided.");
        }
        String url = properties.downstream().registryBaseUrl() + "/api/v1/registry/services/" + serviceName.trim();
        Map<String, Object> entry = restClient.get()
                .uri(url)
                .headers(headers -> {
                    if (bearerToken != null && !bearerToken.isBlank()) {
                        headers.setBearerAuth(bearerToken);
                    }
                })
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});

        if (entry == null || entry.get("containerRepoPath") == null) {
            throw new IllegalStateException("Service '" + serviceName + "' not found in ServiceRepoRegistry.");
        }
        return entry.get("containerRepoPath").toString();
    }
    private String buildSynthesisPrompt(
            ClassAnalysisBlueprint analysis,
            String rulesBlock,
            String blueprintSection) {
        return """
            You are an autonomous Principal Software Quality Architect generating a 4-tier JUnit 5 behavioral test suite.

            ### Mandatory Engineering Rules
            %s

            ### Target Class AST Metadata
            - Package: `%s`
            - Class Name: `%s`
            - Annotations: `%s`
            - Constructors: `%s`
            - Public/Testable Methods: `%s`
            - Detected Infrastructure Dependencies: `%s`
            - Exact Target File Paths to Generate: `%s`

            ### Target Class Source Code (`%s`)
            ```java
            %s
            ```

            ### Canonical 4-Tier Reference Blueprint
            Follow the exact inheritance, `@RunOnTestTier(TestTier.*)`, constructor DI, `TestSliceConfig`, and ANSI SQL patterns shown below:
            %s

            ### Output Contract (Strict JSON Only)
            Return ONLY a valid JSON array of 4 objects (no markdown fences or commentary outside JSON), each with keys:
            - `"tier"`: `"CONTRACT_BASE"` | `"PURE_MOCK"` | `"STUB"` | `"INTEGRATION"`
            - `"relativePath"`: exact repo-relative path under `src/test/java/...`
            - `"content"`: complete, compilable Java 21 source code
            """.formatted(
                rulesBlock,
                analysis.packageName(),
                analysis.className(),
                analysis.annotations(),
                analysis.constructors(),
                analysis.testableMethods(),
                analysis.detectedInfrastructure(),
                analysis.recommendedTestTargets(),
                analysis.sourceFilePath(),
                analysis.rawSourceCode(),
                blueprintSection
        );
    }

    private List<GeneratedTestFile> invokeBifrostSynthesis(String prompt) throws IOException {
        String endpoint = properties.bifrost().baseUrl() + "/v1/chat/completions";

        Map<String, Object> payload = Map.of(
                "model", properties.bifrost().model(),
                "temperature", 0.1,
                "messages", List.of(
                        Map.of("role", "system", "content", "Output strict JSON arrays of Java test files only."),
                        Map.of("role", "user", "content", prompt)
                )
        );

        String rawResponse = restClient.post()
                .uri(endpoint)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> {
                    if (!properties.bifrost().virtualKey().isBlank()) {
                        headers.set("x-bf-vk", properties.bifrost().virtualKey());
                    }
                })
                .body(payload)
                .retrieve()
                .body(String.class);

        JsonNode root = objectMapper.readTree(rawResponse);
        String content = root.path("choices").path(0).path("message").path("content").asText();
        String cleanedJson = stripMarkdownFences(content);

        return objectMapper.readValue(cleanedJson, new TypeReference<>() {});
    }

    private String stripMarkdownFences(String raw) {
        String trimmed = raw == null ? "[]" : raw.strip();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            int lastFence = trimmed.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return trimmed.substring(firstNewline + 1, lastFence).strip();
            }
        }
        return trimmed;
    }

    private void writeGeneratedFiles(Path repoRoot, List<GeneratedTestFile> files) throws IOException {
        for (GeneratedTestFile file : files) {
            Path destination = repoRoot.resolve(file.relativePath()).normalize();
            if (!destination.startsWith(repoRoot)) {
                throw new SecurityException("Refusing to write outside repo root: " + file.relativePath());
            }
            Files.createDirectories(destination.getParent());
            Files.writeString(destination, file.content(), StandardCharsets.UTF_8);
            log.info("Wrote generated [{}] test file -> {}", file.tier(), destination);
        }
    }

    private Map<String, Object> verifyWithBuildService(Path repoRoot, String bearerToken) {
        String url = properties.downstream().verifierMcpUrl();
        Map<String, Object> verifyRequest = Map.of(
                "repoPath", repoRoot.toString(),
                "goal", "test",
                "systemProperties", Map.of("aiops.test.tiers", "all")
        );

        return restClient.post()
                .uri(url)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> {
                    if (bearerToken != null && !bearerToken.isBlank()) {
                        headers.setBearerAuth(bearerToken);
                    }
                })
                .body(verifyRequest)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }
}
