package com.enterprise.aiops.testsynth.api;

import com.enterprise.aiops.testsynth.model.TestSynthesisModels.TestSynthesisRequest;
import com.enterprise.aiops.testsynth.model.TestSynthesisModels.TestSynthesisResponse;
import com.enterprise.aiops.testsynth.service.TestSynthesisOrchestrator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/mcp")
public class McpServerController {

    private static final Logger log = LoggerFactory.getLogger(McpServerController.class);
    private static final String PROTOCOL_VERSION = "2024-11-05";
    private static final String TOOL_NAME = "synthesize_tests";

    private final TestSynthesisOrchestrator orchestrator;
    private final ObjectMapper objectMapper;

    public McpServerController(TestSynthesisOrchestrator orchestrator, ObjectMapper objectMapper) {
        this.orchestrator = orchestrator;
        this.objectMapper = objectMapper;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> handleJsonRpc(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody JsonNode request) {
        JsonNode idNode = request.get("id");
        Object id = idNode == null || idNode.isNull() ? null : (idNode.isNumber() ? idNode.numberValue() : idNode.asText());
        String method = request.path("method").asText("");
        JsonNode params = request.path("params");

        log.debug("MCP JSON-RPC request method={} id={}", method, id);

        if ("notifications/initialized".equals(method) || method.startsWith("notifications/")) {
            return ResponseEntity.accepted().build();
        }

        try {
            return switch (method) {
                case "initialize" -> ResponseEntity.ok(jsonRpcResult(id, buildInitializeResult()));
                case "ping" -> ResponseEntity.ok(jsonRpcResult(id, Map.of()));
                case "tools/list" -> ResponseEntity.ok(jsonRpcResult(id, buildToolsListResult()));
                case "tools/call" -> ResponseEntity.ok(jsonRpcResult(id, handleToolCall(params, authorization)));
                default -> ResponseEntity.ok(jsonRpcError(id, -32601, "Method not found: " + method));
            };
        } catch (IllegalArgumentException e) {
            log.warn("MCP invalid params for method={}: {}", method, e.getMessage());
            return ResponseEntity.ok(jsonRpcError(id, -32602, e.getMessage()));
        } catch (Exception e) {
            log.error("MCP internal error executing method={}", method, e);
            return ResponseEntity.ok(jsonRpcError(id, -32603, "Internal error: " + e.getMessage()));
        }
    }

    private Map<String, Object> buildInitializeResult() {
        return Map.of(
                "protocolVersion", PROTOCOL_VERSION,
                "capabilities", Map.of(
                        "tools", Map.of("listChanged", false)
                ),
                "serverInfo", Map.of(
                        "name", "test-synthesis-agent",
                        "version", "0.1.0"
                )
        );
    }

    private Map<String, Object> buildToolsListResult() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("serviceName", Map.of(
                "type", "string",
                "description", "Registered service identifier in service_repo_registry (e.g., enterprise-aiops-platform, cdotweb)."
        ));
        properties.put("repoRootOverride", Map.of(
                "type", "string",
                "description", "Optional container path override to the repository root (e.g., /workspaces/enterprise-aiops-platform)."
        ));
        properties.put("targetClassPath", Map.of(
                "type", "string",
                "description", "Repo-relative path to the target source file (e.g., src/main/java/.../MyService.java)."
        ));
        properties.put("profile", Map.of(
                "type", "string",
                "description", "Synthesis rule profile: java-test-synthesis or dotnet-test-synthesis.",
                "default", "java-test-synthesis"
        ));
        properties.put("dryRun", Map.of(
                "type", "boolean",
                "description", "If true, returns generated test files without writing them to disk.",
                "default", true
        ));
        properties.put("runVerification", Map.of(
                "type", "boolean",
                "description", "If true, invokes build-verifier-service after writing tests to validate compilation and execution.",
                "default", false
        ));

        Map<String, Object> inputSchema = Map.of(
                "type", "object",
                "properties", properties,
                "required", List.of("serviceName", "targetClassPath")
        );

        Map<String, Object> tool = Map.of(
                "name", TOOL_NAME,
                "description", "Synthesizes a 4-tier JUnit 5 or xUnit test suite (ContractBase, PureMock, Stub, Integration) for a target source class using deterministic AST analysis and architectural rules.",
                "inputSchema", inputSchema
        );

        return Map.of("tools", List.of(tool));
    }

    private Map<String, Object> handleToolCall(JsonNode params, String authorization) throws Exception {
        String toolName = params.path("name").asText("");
        if (!TOOL_NAME.equals(toolName)) {
            throw new IllegalArgumentException("Unknown tool: " + toolName);
        }

        JsonNode argsNode = params.path("arguments");
        if (argsNode.isMissingNode() || !argsNode.isObject()) {
            throw new IllegalArgumentException("Missing or invalid 'arguments' object for tool: " + TOOL_NAME);
        }

        TestSynthesisRequest synthesisRequest = objectMapper.treeToValue(argsNode, TestSynthesisRequest.class);
        TestSynthesisResponse synthesisResponse = orchestrator.synthesizeTests(synthesisRequest, authorization);
        String serializedResponse = objectMapper.writeValueAsString(synthesisResponse);

        return Map.of(
                "content", List.of(Map.of(
                        "type", "text",
                        "text", serializedResponse
                )),
                "isError", false
        );
    }

    private Map<String, Object> jsonRpcResult(Object id, Object result) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("result", result);
        return response;
    }

    private Map<String, Object> jsonRpcError(Object id, int code, String message) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("error", Map.of(
                "code", code,
                "message", message
        ));
        return response;
    }
}
