// incident-triage-agent/src/main/java/com/enterprise/aiops/planner/mcp/McpPlannerController.java
package com.enterprise.aiops.planner.mcp;

import com.enterprise.aiops.contracts.plan.RefactorPlan;
import com.enterprise.aiops.planner.service.ArchitecturePlanSynthesizer;
import com.enterprise.aiops.planner.service.RepoBlueprintScanner;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
public class McpPlannerController {

    private final RepoBlueprintScanner scanner;
    private final ArchitecturePlanSynthesizer synthesizer;
    private final ObjectMapper objectMapper;

    public McpPlannerController(
            RepoBlueprintScanner scanner,
            ArchitecturePlanSynthesizer synthesizer,
            ObjectMapper objectMapper) {
        this.scanner = scanner;
        this.synthesizer = synthesizer;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/mcp")
    public ResponseEntity<Map<String, Object>> handleMcp(@RequestBody JsonNode rpc) {
        JsonNode idNode = rpc.get("id");
        Object id = (idNode == null || idNode.isNull()) ? 1 : (idNode.isNumber() ? idNode.asInt() : idNode.asText());
        String method = rpc.path("method").asText("");

        return switch (method) {
            case "initialize" -> ResponseEntity.ok(Map.of(
                    "jsonrpc", "2.0",
                    "id", id,
                    "result", Map.of(
                            "protocolVersion", "2024-11-05",
                            "capabilities", Map.of("tools", Map.of()),
                            "serverInfo", Map.of(
                                    "name", "incident-triage-planner",
                                    "version", "0.1.0"
                            )
                    )
            ));

            case "notifications/initialized" -> ResponseEntity.ok(Map.of("jsonrpc", "2.0", "id", id, "result", Map.of()));

            case "tools/list" -> ResponseEntity.ok(Map.of(
                    "jsonrpc", "2.0",
                    "id", id,
                    "result", Map.of("tools", List.of(
                            Map.of(
                                    "name", "synthesize_refactor_plan",
                                    "description", "Scans a Java/Spring repository (pom.xml, ArchUnit tests, domain records, services) and generates a multi-step RefactorPlan JSON.",
                                    "inputSchema", Map.of(
                                            "type", "object",
                                            "properties", Map.of(
                                                    "repoDir", Map.of("type", "string", "description", "Container path to target repository, e.g. /repos/spring-di-refactor-slice"),
                                                    "targetSourcePath", Map.of("type", "string", "description", "Optional primary spaghetti entrypoint file path"),
                                                    "goal", Map.of("type", "string", "description", "Refactoring or incident remediation goal")
                                            ),
                                            "required", List.of("repoDir", "goal")
                                    )
                            )
                    ))
            ));

            case "tools/call" -> executeTool(id, rpc.path("params"));

            default -> ResponseEntity.ok(Map.of(
                    "jsonrpc", "2.0",
                    "id", id,
                    "error", Map.of("code", -32601, "message", "Method not found: " + method)
            ));
        };
    }

    private ResponseEntity<Map<String, Object>> executeTool(Object id, JsonNode params) {
        String toolName = params.path("name").asText("");
        JsonNode args = params.path("arguments");
        String repoDir = args.path("repoDir").asText("/repos/spring-di-refactor-slice");
        String targetSourcePath = args.path("targetSourcePath").asText(null);
        String goal = args.path("goal").asText("");

        if (!"synthesize_refactor_plan".equals(toolName)) {
            return ResponseEntity.ok(Map.of(
                    "jsonrpc", "2.0",
                    "id", id,
                    "error", Map.of("code", -32602, "message", "Unknown MCP tool: " + toolName)
            ));
        }

        try {
            RepoBlueprintScanner.RepoBlueprint bp = scanner.scan(repoDir);
            RefactorPlan plan = synthesizer.synthesize(repoDir, goal, targetSourcePath, bp);
            String textJson = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(plan);
            return ResponseEntity.ok(Map.of(
                    "jsonrpc", "2.0",
                    "id", id,
                    "result", Map.of(
                            "content", List.of(Map.of("type", "text", "text", textJson)),
                            "isError", false
                    )
            ));
        } catch (Exception e) {
            return ResponseEntity.ok(Map.of(
                    "jsonrpc", "2.0",
                    "id", id,
                    "result", Map.of(
                            "content", List.of(Map.of("type", "text", "text", "MCP tool error: " + e.getMessage())),
                            "isError", true
                    )
            ));
        }
    }
}
