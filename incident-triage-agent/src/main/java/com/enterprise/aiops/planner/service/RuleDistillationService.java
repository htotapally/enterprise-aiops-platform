// incident-triage-agent/src/main/java/com/enterprise/aiops/planner/service/RuleDistillationService.java
package com.enterprise.aiops.planner.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;

@Service
public class RuleDistillationService {

    private static final Logger log = LoggerFactory.getLogger(RuleDistillationService.class);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final PlanningRuleRepository ruleRepository;
    private final String model;

    public RuleDistillationService(
            RestClient.Builder builder,
            ObjectMapper objectMapper,
            PlanningRuleRepository ruleRepository,
            @Value("${planner.bifrost.base-url:http://" + "host.docker.internal" + ":18080}") String bifrostBaseUrl,
            @Value("${planner.bifrost.model:gemini/gemini-3.5-flash-lite}") String model) {
        this.objectMapper = objectMapper;
        this.ruleRepository = ruleRepository;
        this.model = model;
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(Duration.ofSeconds(15));
        rf.setReadTimeout(Duration.ofSeconds(120));
        this.restClient = builder.baseUrl(bifrostBaseUrl).requestFactory(rf).build();
    }

    public Map<String, Object> recordObservationAndLearn(String repoDir, String goal, String diagnostics) throws Exception {
        String existingRules = ruleRepository.renderActiveRulesBlock();

        String prompt = """
            You are an Enterprise AIOps Rule Distiller. A code-generation run failed with the diagnostics below.
            Extract ONE concise, generalizable planning rule (not hardcoded to a single business class name) that prevents this class of error in future RefactorPlans.
            If an existing rule already covers it, return its existing `ruleCode` so its observation count is incremented.

            === Existing Rules ===
            %s

            === Goal ===
            %s

            === Failure Diagnostics ===
            %s

            Output ONLY a valid JSON object:
            {
              "ruleCode": "LEARNED-XXX or existing PLAN-XX",
              "stackTag": "java-spring",
              "priority": 80,
              "ruleText": "Actionable rule for the planner prompt..."
            }
            """.formatted(existingRules, goal, diagnostics);

        Map<String, Object> payload = Map.of(
                "model", model,
                "temperature", 0.1,
                "messages", List.of(
                        Map.of("role", "system", "content", "Return ONLY valid JSON with keys ruleCode, stackTag, priority, ruleText."),
                        Map.of("role", "user", "content", prompt)
                )
        );

        String raw = restClient.post()
                .uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(String.class);

        String content = objectMapper.readTree(raw)
                .path("choices").path(0).path("message").path("content").asText();
        String cleaned = content.replaceAll("(?s)^```(?:json)?\\s*", "").replaceAll("(?s)\\s*```$", "").trim();
        JsonNode learned = objectMapper.readTree(cleaned);

        String ruleCode = learned.path("ruleCode").asText("LEARNED-" + Math.abs(cleaned.hashCode() % 10000));
        String stackTag = learned.path("stackTag").asText("java-spring");
        int priority = learned.path("priority").asInt(80);
        String ruleText = learned.path("ruleText").asText();

        ruleRepository.upsertRule(ruleCode, stackTag, priority, ruleText, "AUTO_LEARNED", true);
        log.info("[RULE-DISTILLER] Recorded observation -> upserted ruleCode={} ({})", ruleCode, stackTag);

        return Map.of(
                "status", "RULE_RECORDED",
                "ruleCode", ruleCode,
                "stackTag", stackTag,
                "ruleText", ruleText
        );
    }
}
