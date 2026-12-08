// incident-triage-agent/src/main/java/com/enterprise/aiops/planner/service/ArchitecturePlanSynthesizer.java
package com.enterprise.aiops.planner.service;

import com.enterprise.aiops.contracts.plan.PlanStep;
import com.enterprise.aiops.contracts.plan.RefactorPlan;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ArchitecturePlanSynthesizer {

    private static final Logger log = LoggerFactory.getLogger(ArchitecturePlanSynthesizer.class);
    private static final Pattern JSON_FENCE = Pattern.compile("```(?:json)?\\s*(\\{.*\\})\\s*```", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern RAW_JSON = Pattern.compile("\\{\\s*\"(?:repoDir|steps)\".*\\}", Pattern.DOTALL);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final PlanningRuleRepository ruleRepository;
    private final String model;

    public ArchitecturePlanSynthesizer(
            RestClient.Builder builder,
            ObjectMapper objectMapper,
            PlanningRuleRepository ruleRepository,
            @Value("${planner.bifrost.base-url:http://" + "host.docker.internal" + ":18080}") String bifrostBaseUrl,
            @Value("${planner.bifrost.model:gemini/gemini-3.5-flash-lite}") String model,
            @Value("${planner.bifrost.timeout-seconds:600}") int timeoutSeconds) {
        this.objectMapper = objectMapper;
        this.ruleRepository = ruleRepository;
        this.model = model;
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(Duration.ofSeconds(15));
        rf.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        this.restClient = builder
                .baseUrl(bifrostBaseUrl)
                .requestFactory(rf)
                .build();
    }


    public RefactorPlan synthesize(String repoDir, String goal, RepoBlueprintScanner.RepoBlueprint bp) throws Exception {
        return synthesize(repoDir, goal, null, bp);
    }

    public RefactorPlan synthesize(
            String repoDir,
            String goal,
            String spaghettiLocation,
            RepoBlueprintScanner.RepoBlueprint bp) throws Exception {
        String prompt = buildPlannerPrompt(repoDir, goal, spaghettiLocation, bp);
        String traceparent = buildTraceparentHeader();
        log.info("Synthesizing ArchitecturePlan via Bifrost model={} for repo={} (traceparent={})",
                model, repoDir, traceparent);

        Map<String, Object> requestBody = Map.of(
                "model", model,
                "temperature", 0.1,
                "messages", List.of(
                        Map.of("role", "system", "content",
                                "You are a Principal Java 21 / Spring Boot 3 Software Architect. Output ONLY valid JSON matching the requested schema. No prose or markdown outside the JSON."),
                        Map.of("role", "user", "content", prompt)
                )
        );

        RestClient.RequestBodySpec spec = restClient.post()
                .uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON);

        if (traceparent != null) {
            spec = spec.header("traceparent", traceparent);
        }

        String rawResponse = spec.body(requestBody)
                .retrieve()
                .body(String.class);

        JsonNode root = objectMapper.readTree(rawResponse);
        String content = root.path("choices").path(0).path("message").path("content").asText("");
        String jsonPayload = extractJsonObject(content);

        RefactorPlan rawPlan = objectMapper.readValue(jsonPayload, RefactorPlan.class);
        return normalizePlan(repoDir, goal, bp, rawPlan);
    }

    private String buildTraceparentHeader() {
        SpanContext ctx = Span.current().getSpanContext();
        if (!ctx.isValid()) {
            return null;
        }
        return String.format("00-%s-%s-%s",
                ctx.getTraceId(),
                ctx.getSpanId(),
                ctx.getTraceFlags().asHex());
    }

    private String buildPlannerPrompt(
            String repoDir,
            String goal,
            String spaghettiLocation,
            RepoBlueprintScanner.RepoBlueprint bp) {
        String focusSection = (spaghettiLocation != null && !spaghettiLocation.isBlank())
                ? "Primary Spaghetti Entrypoint: " + spaghettiLocation + "\n"
                : "";

        String dynamicRules = ruleRepository.renderActiveRulesBlock();

        return """
            Analyze the repository blueprint below and produce a complete, executable multi-step RefactorPlan JSON.

            Target Repository: %s
            Base Package: %s (path prefix: src/main/java/%s)
            %sRefactoring / Incident Goal:
            %s

            === Existing src/main/java Files ===
            %s

            === Existing src/test/java Files ===
            %s

            === Architecture Guardrail Tests (MUST PASS) ===
            %s

            === Repository Conventions ===
            %s

            === Canonical Imports Reference ===
            %s

            === Full Source Code of Existing Main Classes ===
            %s

            PLANNING RULES (CRITICAL - DYNAMICALLY LOADED FROM KNOWLEDGE BASE):
            %s

            OUTPUT SCHEMA (Output ONLY this JSON object):
            {
              "repoDir": "%s",
              "goal": "%s",
              "steps": [
                {
                  "step": 1,
                  "name": "Short description of Step 1",
                  "gate": "compile",
                  "targets": [
                    "src/main/java/%s/..."
                  ],
                  "instructions": {
                    "src/main/java/%s/...": "Detailed implementation instructions..."
                  }
                },
                {
                  "step": 2,
                  "name": "Create unit tests and verify ArchitectureGuardrailTest",
                  "gate": "test",
                  "targets": [
                    "src/test/java/%s/..."
                  ],
                  "instructions": {
                    "src/test/java/%s/...": "Detailed JUnit 5 + Mockito test instructions..."
                  }
                }
              ]
            }
            """.formatted(
                repoDir,
                bp.basePackage(),
                bp.basePackagePath(),
                focusSection,
                goal,
                String.join("\n", bp.existingMainFiles()),
                String.join("\n", bp.existingTestFiles()),
                bp.archUnitRules(),
                bp.conventions(),
                bp.canonicalImportsSummary(),
                bp.sourceCodeContext(),
                dynamicRules,
                repoDir,
                goal.replace("\"", "\\\""),
                bp.basePackagePath(),
                bp.basePackagePath(),
                bp.basePackagePath(),
                bp.basePackagePath()
        );
    }

    private String extractJsonObject(String raw) {
        Matcher fence = JSON_FENCE.matcher(raw);
        if (fence.find()) {
            return fence.group(1).trim();
        }
        Matcher rawMatch = RAW_JSON.matcher(raw);
        if (rawMatch.find()) {
            return rawMatch.group(0).trim();
        }
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return raw.substring(start, end + 1).trim();
        }
        throw new IllegalStateException("Planner LLM did not return valid JSON object:\n" + raw);
    }

    private RefactorPlan normalizePlan(
            String repoDir,
            String goal,
            RepoBlueprintScanner.RepoBlueprint bp,
            RefactorPlan candidate) {
        List<PlanStep> normalizedSteps = new ArrayList<>();
        int idx = 1;
        for (PlanStep st : candidate.steps()) {
            List<String> fixedTargets = new ArrayList<>();
            Map<String, String> fixedInstructions = new LinkedHashMap<>();

            for (String rawTarget : st.targets()) {
                String norm = normalizeJavaPath(rawTarget, bp.basePackagePath());
                fixedTargets.add(norm);
                String instr = st.instructions() != null ? st.instructions().getOrDefault(rawTarget, "") : "";
                fixedInstructions.put(norm, instr);
            }

            boolean isTestStep = fixedTargets.stream().allMatch(t -> t.startsWith("src/test/"));
            String gate = isTestStep ? "test" : (st.gate() == null || st.gate().isBlank() ? "compile" : st.gate());

            normalizedSteps.add(new PlanStep(
                    idx++,
                    st.name(),
                    gate,
                    fixedTargets,
                    fixedInstructions
            ));
        }
        return new RefactorPlan(repoDir, goal, normalizedSteps);
    }

    private String normalizeJavaPath(String path, String basePkgPath) {
        String norm = path.replace('\\', '/').trim();
        if (norm.startsWith("src/main/java/") || norm.startsWith("src/test/java/")) {
            return norm;
        }
        if (norm.startsWith("test/")) {
            return "src/test/java/" + basePkgPath + "/" + norm.substring("test/".length());
        }
        if (norm.endsWith("Test.java")) {
            return "src/test/java/" + basePkgPath + "/" + norm;
        }
        return "src/main/java/" + basePkgPath + "/" + norm;
    }
}
