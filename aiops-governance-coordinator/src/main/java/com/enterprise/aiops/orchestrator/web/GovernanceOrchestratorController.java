// aiops-governance-coordinator/src/main/java/com/enterprise/aiops/orchestrator/web/GovernanceOrchestratorController.java
package com.enterprise.aiops.orchestrator.web;

import com.enterprise.aiops.orchestrator.policy.GovernancePolicyEngine;
import com.enterprise.aiops.orchestrator.service.GovernanceWorkflowOrchestrator;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
public class GovernanceOrchestratorController {

    private final GovernanceWorkflowOrchestrator orchestrator;
    private final GovernancePolicyEngine policyEngine;
    private final String publicBaseUrl;

    public GovernanceOrchestratorController(
            GovernanceWorkflowOrchestrator orchestrator,
            GovernancePolicyEngine policyEngine,
            @Value("${coordinator.public-base-url:http://aiops-governance-coordinator:8089}") String publicBaseUrl) {
        this.orchestrator = orchestrator;
        this.policyEngine = policyEngine;
        this.publicBaseUrl = publicBaseUrl;
    }

    public record GovernanceRequest(
            String runId,
            String repoDir,
            String goal,
            String targetSourcePath,
            String policyProfile
    ) {}

    @PostMapping("/api/governance/execute")
    public ResponseEntity<Map<String, Object>> execute(@RequestBody GovernanceRequest req) throws Exception {
        return ResponseEntity.ok(orchestrator.executeWorkflow(
                req.runId(),
                req.repoDir(),
                req.goal(),
                req.targetSourcePath(),
                req.policyProfile()
        ));
    }

    @GetMapping("/api/governance/policies")
    public List<Map<String, Object>> listPolicies() {
        return policyEngine.listAllProfiles();
    }

    @PostMapping("/api/governance/policies")
    public ResponseEntity<Map<String, Object>> savePolicy(@RequestBody GovernancePolicyEngine.PolicyProfile profile) {
        policyEngine.upsertProfile(profile);
        return ResponseEntity.ok(Map.of("status", "SAVED", "profileName", profile.profileName()));
    }

    @GetMapping({"/.well-known/agent.json", "/.well-known/agent-card.json"})
    public Map<String, Object> agentCard() {
        String a2aEndpoint = publicBaseUrl + "/a2a";
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("name", "aiops-governance-coordinator");
        card.put("description", "Aggregate AIOps Supervisor Agent coordinating Build Verifier (#1), AST Code Transformer (#2), and Incident Triage Planner (#3) with graded policy evaluation and end-to-end Langfuse tracing.");
        card.put("version", "0.1.0");
        card.put("protocolVersion", "1.0");
        card.put("url", a2aEndpoint);
        card.put("preferredTransport", "JSONRPC");
        card.put("supportedInterfaces", List.of(
                Map.of("url", a2aEndpoint, "protocolBinding", "JSONRPC", "protocolVersion", "1.0")
        ));
        card.put("defaultInputModes", List.of("application/json"));
        card.put("defaultOutputModes", List.of("application/json"));
        card.put("capabilities", Map.of("streaming", false, "pushNotifications", false));
        card.put("skills", List.of(
                Map.of(
                        "id", "govern-autonomous-remediation",
                        "name", "Govern Autonomous Remediation",
                        "description", "Runs baseline verification, synthesizes a plan, executes AST refactoring, and enforces graded ArchUnit/JUnit policy sign-off."
                )
        ));
        return card;
    }

    @PostMapping("/a2a")
    public ResponseEntity<Map<String, Object>> handleA2a(@RequestBody JsonNode rpc) throws Exception {
        String id = rpc.path("id").asText("gov-1");
        String contextId = rpc.path("params").path("message").path("contextId").asText("ctx-" + id);
        JsonNode data = rpc.path("params").path("message").path("parts").path(0).path("data");

        String repoDir = data.path("repoDir").asText("/repos/spring-di-refactor-slice");
        String goal = data.path("goal").asText();
        String targetSourcePath = data.path("targetSourcePath").asText(null);
        String policyProfile = data.path("policyProfile").asText("default-learning");

        Map<String, Object> report = orchestrator.executeWorkflow(id, repoDir, goal, targetSourcePath, policyProfile);
        boolean accepted = report.get("policyDecision") instanceof GovernancePolicyEngine.PolicyDecision d && d.accepted();

        Map<String, Object> task = Map.of(
                "id", id,
                "contextId", contextId,
                "status", Map.of(
                        "state", accepted ? "TASK_STATE_COMPLETED" : "TASK_STATE_FAILED",
                        "timestamp", Instant.now().toString()
                ),
                "artifacts", List.of(
                        Map.of(
                                "artifactId", "art-" + id,
                                "name", "governance-audit-report",
                                "parts", List.of(Map.of("data", report))
                        )
                )
        );

        return ResponseEntity.ok(Map.of(
                "jsonrpc", "2.0",
                "id", id,
                "result", Map.of("task", task)
        ));
    }
}
