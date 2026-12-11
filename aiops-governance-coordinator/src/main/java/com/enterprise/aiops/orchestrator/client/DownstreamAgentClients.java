package com.enterprise.aiops.orchestrator.client;

import com.enterprise.aiops.orchestrator.config.AgentRegistry;
import com.enterprise.aiops.orchestrator.config.AgentRegistry.AgentDescriptor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.trace.Span;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class DownstreamAgentClients {

    private static final Logger log = LoggerFactory.getLogger(DownstreamAgentClients.class);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final AgentRegistry registry;

    public DownstreamAgentClients(
            RestClient instrumentedRestClient,
            ObjectMapper objectMapper,
            AgentRegistry registry) {
        this.restClient = instrumentedRestClient;
        this.objectMapper = objectMapper;
        this.registry = registry;
    }

    public record GateOutcome(boolean passed, String goal, String workspacePath, String diagnostics) {}

    /**
     * Calls Agent #1 (build-verifier-service) over MCP.
     */
    public GateOutcome callBuildVerifier(String repoDir, String goal) {
        String repoRootPrefix = registry.workspaceMapping().repoRootPrefix();
        String verifierRootPrefix = registry.workspaceMapping().verifierRootPrefix();
        AgentDescriptor verifier = registry.requireAgent("verifier");

        String workspacePath = repoDir.startsWith(repoRootPrefix)
                ? verifierRootPrefix + repoDir.substring(repoRootPrefix.length())
                : repoDir;

        String toolName = (verifier.toolName() != null && !verifier.toolName().isBlank())
                ? verifier.toolName()
                : "verify_maven_build";

        Map<String, Object> mcpBody = Map.of(
                "jsonrpc", "2.0",
                "id", "ver-" + UUID.randomUUID().toString().substring(0, 8),
                "method", "tools/call",
                "params", Map.of(
                        "name", toolName,
                        "arguments", Map.of(
                                "workspacePath", workspacePath,
                                "goal", goal
                        )
                )
        );

        log.info("[AGENT-1][MCP] Calling build-verifier-service goal={} workspace={} traceId={}",
                goal, workspacePath, Span.current().getSpanContext().getTraceId());

        try {
            String raw = restClient.post()
                    .uri(verifier.resolvedUrl("/mcp"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(mcpBody)
                    .retrieve()
                    .body(String.class);

            JsonNode root = objectMapper.readTree(raw);
            JsonNode result = root.path("result");
            String text = result.path("content").path(0).path("text").asText(raw);

            boolean passed = false;
            try {
                JsonNode diagJson = objectMapper.readTree(text);
                passed = diagJson.path("success").asBoolean(false);
            } catch (Exception ignored) {
                passed = text.replace(" ", "").contains("\"success\":true");
            }

            return new GateOutcome(passed, goal, workspacePath, text);
        } catch (Exception e) {
            return new GateOutcome(false, goal, workspacePath, "Verifier error: " + e.getMessage());
        }
    }

    /**
     * Calls Agent #3 (incident-triage-agent) over A2A v1.0 with execute=false to synthesize the RefactorPlan.
     */
    public JsonNode callPlannerAgent(String runId, String repoDir, String goal, String targetSourcePath) throws Exception {
        AgentDescriptor planner = registry.requireAgent("planner");

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("repoDir", repoDir);
        data.put("goal", goal);
        data.put("execute", false);
        if (targetSourcePath != null && !targetSourcePath.isBlank()) {
            data.put("targetSourcePath", targetSourcePath);
        }

        Map<String, Object> a2aReq = Map.of(
                "jsonrpc", "2.0",
                "id", "plan-" + runId,
                "method", "SendMessage",
                "params", Map.of(
                        "message", Map.of(
                                "messageId", "msg-plan-" + runId,
                                "role", "user",
                                "parts", List.of(Map.of("data", data))
                        )
                )
        );

        log.info("[AGENT-3][A2A] Calling incident-triage-agent (plan-only) traceId={}",
                Span.current().getSpanContext().getTraceId());

        String raw = restClient.post()
                .uri(planner.resolvedUrl("/a2a"))
                .header("A2A-Version", "1.0")
                .contentType(MediaType.APPLICATION_JSON)
                .body(a2aReq)
                .retrieve()
                .body(String.class);

        JsonNode rpcResp = objectMapper.readTree(raw);
        if (rpcResp.has("error")) {
            throw new IllegalStateException("Planner A2A JSON-RPC error: " + rpcResp.path("error").toString());
        }

        JsonNode resultNode = rpcResp.path("result");
        JsonNode task = resultNode.has("task") ? resultNode.path("task") : resultNode;
        String state = task.path("status").path("state").asText("");
        JsonNode planNode = task.path("artifacts").path(0).path("parts").path(0).path("data");

        if ("TASK_STATE_FAILED".equals(state) || planNode.isMissingNode() || planNode.isNull() || planNode.path("steps").isEmpty()) {
            throw new IllegalStateException("Planner agent returned failed/empty plan (state=" + state + "): " + raw);
        }

        return planNode;
    }

    /**
     * Calls Agent #2 (ast-code-transformer-agent) over A2A v1.0 with the synthesized RefactorPlan.
     */
    public JsonNode callTransformerAgent(String runId, JsonNode refactorPlan) throws Exception {
        AgentDescriptor transformer = registry.requireAgent("transformer");

        Map<String, Object> a2aReq = Map.of(
                "jsonrpc", "2.0",
                "id", "exec-" + runId,
                "method", "SendMessage",
                "params", Map.of(
                        "message", Map.of(
                                "messageId", "msg-exec-" + runId,
                                "role", "user",
                                "parts", List.of(Map.of("data", refactorPlan))
                        )
                )
        );

        log.info("[AGENT-2][A2A] Calling ast-code-transformer-agent traceId={}",
                Span.current().getSpanContext().getTraceId());

        String raw = restClient.post()
                .uri(transformer.resolvedUrl("/a2a"))
                .header("A2A-Version", "1.0")
                .contentType(MediaType.APPLICATION_JSON)
                .body(a2aReq)
                .retrieve()
                .body(String.class);

        return objectMapper.readTree(raw);
    }

    public JsonNode recordFailureObservation(String repoDir, String goal, String diagnostics) {
        AgentDescriptor planner = registry.requireAgent("planner");
        String obsPath = (planner.observationsPath() != null && !planner.observationsPath().isBlank())
                ? planner.observationsPath()
                : "/api/planner/observations";

        try {
            Map<String, Object> body = Map.of(
                    "repoDir", repoDir,
                    "goal", goal,
                    "diagnostics", diagnostics
            );
            String obsUrl = planner.normalizedBaseUrl() + obsPath;
            log.info("[AGENT-3][LEARN] Sending failure observation to {}", obsUrl);
            String raw = restClient.post()
                    .uri(obsUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            return objectMapper.readTree(raw);
        } catch (Exception e) {
            log.warn("[AGENT-3][LEARN] Could not record observation: {}", e.getMessage());
            return objectMapper.createObjectNode().put("error", e.getMessage());
        }
    }
}
