// incident-triage-agent/src/main/java/com/enterprise/aiops/planner/web/TriagePlannerController.java
package com.enterprise.aiops.planner.web;

import com.enterprise.aiops.contracts.plan.RefactorPlan;
import com.enterprise.aiops.contracts.triage.IncidentEvent;
import com.enterprise.aiops.planner.a2a.A2ATaskStore;
import com.enterprise.aiops.planner.service.ArchitecturePlanSynthesizer;
import com.enterprise.aiops.planner.service.IncidentFingerprintService;
import com.enterprise.aiops.planner.service.PlanningRuleRepository;
import com.enterprise.aiops.planner.service.RepoBlueprintScanner;
import com.enterprise.aiops.planner.service.RuleDistillationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
public class TriagePlannerController {

    private final RepoBlueprintScanner scanner;
    private final ArchitecturePlanSynthesizer synthesizer;
    private final IncidentFingerprintService fingerprintService;
    private final PlanningRuleRepository ruleRepository;
    private final RuleDistillationService ruleDistillationService;
    private final A2ATaskStore taskStore;
    private final ObjectMapper objectMapper;
    private final String publicBaseUrl;

    public TriagePlannerController(
            RepoBlueprintScanner scanner,
            ArchitecturePlanSynthesizer synthesizer,
            IncidentFingerprintService fingerprintService,
            PlanningRuleRepository ruleRepository,
            RuleDistillationService ruleDistillationService,
            A2ATaskStore taskStore,
            ObjectMapper objectMapper,
            @Value("${planner.public-base-url:http://incident-triage-agent:8088}") String publicBaseUrl) {
        this.scanner = scanner;
        this.synthesizer = synthesizer;
        this.fingerprintService = fingerprintService;
        this.ruleRepository = ruleRepository;
        this.ruleDistillationService = ruleDistillationService;
        this.taskStore = taskStore;
        this.objectMapper = objectMapper;
        this.publicBaseUrl = publicBaseUrl;
    }


    public record PlanRequest(
            String taskId,
            String serviceName,
            String repoDir,
            String goal,
            String rootException,
            List<String> appCallChain,
            String targetSourcePath,
            boolean forceReplan
    ) {}

    public record ObservationRequest(String repoDir, String goal, String diagnostics) {}
    
    @PostMapping("/api/planner/synthesize")
    public ResponseEntity<RefactorPlan> synthesizeOnly(@RequestBody PlanRequest req) throws Exception {
        RepoBlueprintScanner.RepoBlueprint blueprint = scanner.scan(req.repoDir());
        RefactorPlan plan = synthesizer.synthesize(
                req.repoDir(),
                req.goal(),
                req.targetSourcePath(),
                blueprint
        );
        return ResponseEntity.ok(plan);
    }

    @PostMapping("/api/triage/plan")
    public ResponseEntity<Map<String, Object>> triageAndPlan(@RequestBody PlanRequest req) throws Exception {
        String serviceName = req.serviceName() != null ? req.serviceName() : "spring-di-refactor-slice";
        IncidentEvent event = fingerprintService.createEvent(
                serviceName,
                req.repoDir(),
                req.rootException() != null ? req.rootException() : "ArchitectureViolation",
                req.goal(),
                req.appCallChain(),
                req.targetSourcePath()
        );

        boolean shouldProcess = fingerprintService.registerIfNew(event, req.forceReplan());
        if (!shouldProcess) {
            return ResponseEntity.ok(Map.of(
                    "status", "DEDUPLICATED",
                    "fingerprint", event.fingerprint(),
                    "message", "Incident already triaged. Pass forceReplan=true to regenerate."
            ));
        }

        RepoBlueprintScanner.RepoBlueprint blueprint = scanner.scan(req.repoDir());
        RefactorPlan plan = synthesizer.synthesize(
                req.repoDir(),
                req.goal(),
                req.targetSourcePath(),
                blueprint
        );
        fingerprintService.markPlanGenerated(
                event.fingerprint(),
                objectMapper.writeValueAsString(plan),
                "PLANNED"
        );

        return ResponseEntity.ok(Map.of(
                "status", "PLANNED",
                "fingerprint", event.fingerprint(),
                "plan", plan
        ));
    }

    @PostMapping("/v1/logs")
    public ResponseEntity<Map<String, Object>> receiveOtlpLogs(@RequestBody JsonNode otlpPayload) throws Exception {
        List<String> triaged = new ArrayList<>();
        for (JsonNode resourceLog : otlpPayload.path("resourceLogs")) {
            String serviceName = extractResourceAttr(resourceLog, "service.name", "unknown-service");
            String repoDir = extractResourceAttr(resourceLog, "repo.dir", "/repos/spring-di-refactor-slice");

            for (JsonNode scopeLog : resourceLog.path("scopeLogs")) {
                for (JsonNode logRecord : scopeLog.path("logRecords")) {
                    String severity = logRecord.path("severityText").asText("");
                    int severityNum = logRecord.path("severityNumber").asInt(0);
                    if (!"ERROR".equalsIgnoreCase(severity) && severityNum < 17) {
                        continue;
                    }
                    String body = logRecord.path("body").path("stringValue").asText("");
                    String exceptionType = extractLogAttr(logRecord, "exception.type", "RuntimeException");
                    String targetPath = extractLogAttr(logRecord, "code.filepath", "");

                    String goal = "Investigate and remediate production ERROR in " + serviceName + ": " + exceptionType + " - " + body;
                    PlanRequest req = new PlanRequest(
                            null, serviceName, repoDir, goal, exceptionType, List.of(body), targetPath, false
                    );
                    ResponseEntity<Map<String, Object>> res = triageAndPlan(req);
                    if (res.getBody() != null) {
                        triaged.add(String.valueOf(res.getBody().get("fingerprint")));
                    }
                }
            }
        }
        return ResponseEntity.ok(Map.of("partialSuccess", Map.of(), "triagedFingerprints", triaged));
    }
    
    @GetMapping({"/.well-known/agent.json", "/.well-known/agent-card.json"})
    public Map<String, Object> agentCard() {
        String a2aEndpoint = publicBaseUrl + "/a2a";
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("name", "incident-triage-agent");
        card.put("description", "Pure Scout & Architecture Planning Agent that fingerprints incidents, scans Java/Spring repositories, and synthesizes multi-step RefactorPlans.");
        card.put("version", "0.1.0");
        card.put("protocolVersion", "1.0");
        card.put("url", a2aEndpoint);
        card.put("preferredTransport", "JSONRPC");
        card.put("supportedInterfaces", List.of(
                Map.of("url", a2aEndpoint, "protocolBinding", "JSONRPC", "protocolVersion", "1.0")
        ));
        card.put("defaultInputModes", List.of("application/json", "text/plain"));
        card.put("defaultOutputModes", List.of("application/json", "text/plain"));
        card.put("capabilities", Map.of("streaming", false, "pushNotifications", false));
        card.put("skills", List.of(
                Map.of(
                        "id", "synthesize-architecture-plan",
                        "name", "Synthesize Architecture Plan",
                        "description", "Scans pom.xml, ArchUnit tests, and domain classes to generate a multi-step RefactorPlan."
                )
        ));
        return card;
    }

    @PostMapping("/a2a")
    public ResponseEntity<Map<String, Object>> handleA2a(@RequestBody JsonNode rpc) {
        JsonNode idNode = rpc.get("id");
        Object id = (idNode == null || idNode.isNull()) ? "req-1" : (idNode.isNumber() ? idNode.asInt() : idNode.asText());
        String method = rpc.path("method").asText("SendMessage");

        if ("GetTask".equals(method) || "tasks/get".equals(method)) {
            String taskId = rpc.path("params").path("id").asText();
            Map<String, Object> task = taskStore.get(taskId);
            if (task == null) {
                return ResponseEntity.ok(Map.of(
                        "jsonrpc", "2.0",
                        "id", id,
                        "error", Map.of("code", -32001, "message", "Task not found: " + taskId)
                ));
            }
            return ResponseEntity.ok(Map.of("jsonrpc", "2.0", "id", id, "result", task));
        }

        String taskId = String.valueOf(id);
        String contextId = rpc.path("params").path("message").path("contextId").asText("ctx-" + taskId);
        taskStore.putWorking(taskId, contextId);

        try {
            JsonNode dataNode = rpc.path("params").path("message").path("parts").path(0).path("data");
            String repoDir = dataNode.path("repoDir").asText("/repos/spring-di-refactor-slice");
            String goal = dataNode.path("goal").asText();
            String targetSourcePath = dataNode.path("targetSourcePath").asText(null);

            RepoBlueprintScanner.RepoBlueprint blueprint = scanner.scan(repoDir);
            RefactorPlan plan = synthesizer.synthesize(repoDir, goal, targetSourcePath, blueprint);

            taskStore.putCompleted(taskId, contextId, plan != null ? plan : Map.of());
            return ResponseEntity.ok(Map.of(
                    "jsonrpc", "2.0",
                    "id", id,
                    "result", taskStore.asSendMessageResult(taskId)
            ));
        } catch (Exception e) {
            taskStore.putFailed(taskId, contextId, e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            return ResponseEntity.ok(Map.of(
                    "jsonrpc", "2.0",
                    "id", id,
                    "result", taskStore.asSendMessageResult(taskId)
            ));
        }
    }

    public record RuleUpsertRequest(String ruleCode, String stackTag, int priority, String ruleText, boolean enabled) {}

    @PostMapping("/api/planner/rules")
    public ResponseEntity<Map<String, Object>> upsertRule(@RequestBody RuleUpsertRequest req) {
        ruleRepository.upsertRule(
                req.ruleCode(),
                req.stackTag() != null ? req.stackTag() : "java-spring",
                req.priority() > 0 ? req.priority() : 100,
                req.ruleText(),
                "MANUAL_API",
                req.enabled()
        );
        return ResponseEntity.ok(Map.of("status", "SAVED", "ruleCode", req.ruleCode()));
    }
    
    @GetMapping("/api/planner/rules")
    public List<Map<String, Object>> listRules() {
        return ruleRepository.listAllRules();
    }

    @PostMapping("/api/planner/observations")
    public ResponseEntity<Map<String, Object>> recordObservation(@RequestBody ObservationRequest obs) throws Exception {
        return ResponseEntity.ok(ruleDistillationService.recordObservationAndLearn(
                obs.repoDir(), obs.goal(), obs.diagnostics()
        ));
    }
    
    private String extractResourceAttr(JsonNode resourceLog, String key, String fallback) {
        for (JsonNode attr : resourceLog.path("resource").path("attributes")) {
            if (key.equals(attr.path("key").asText())) {
                return attr.path("value").path("stringValue").asText(fallback);
            }
        }
        return fallback;
    }

    private String extractLogAttr(JsonNode logRecord, String key, String fallback) {
        for (JsonNode attr : logRecord.path("attributes")) {
            if (key.equals(attr.path("key").asText())) {
                return attr.path("value").path("stringValue").asText(fallback);
            }
        }
        return fallback;
    }
    
}
