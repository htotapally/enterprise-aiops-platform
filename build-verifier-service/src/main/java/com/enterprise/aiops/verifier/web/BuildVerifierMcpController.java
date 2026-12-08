package com.enterprise.aiops.verifier.web;

import com.enterprise.aiops.contracts.a2a.A2AJsonRpcRequest;
import com.enterprise.aiops.contracts.a2a.A2AJsonRpcResponse;
import com.enterprise.aiops.contracts.build.BuildVerificationPort;
import com.enterprise.aiops.contracts.build.BuildVerificationRequest;
import com.enterprise.aiops.contracts.build.BuildVerificationResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/mcp")
public class BuildVerifierMcpController {

    private final BuildVerificationPort verificationPort;
    private final ObjectMapper objectMapper;

    public BuildVerifierMcpController(BuildVerificationPort verificationPort, ObjectMapper objectMapper) {
        this.verificationPort = verificationPort;
        this.objectMapper = objectMapper;
    }

    @PostMapping
    public A2AJsonRpcResponse handleMcp(@RequestBody A2AJsonRpcRequest request) {
        return switch (request.method()) {
            case "initialize" -> A2AJsonRpcResponse.success(request.id(), Map.of(
                "protocolVersion", "2024-11-05",
                "serverInfo", Map.of("name", "build-verifier-mcp", "version", "0.1.0"),
                "capabilities", Map.of("tools", Map.of())
            ));

            case "tools/list" -> A2AJsonRpcResponse.success(request.id(), Map.of(
                "tools", List.of(Map.of(
                    "name", "verify_maven_build",
                    "description", "Execute Maven compile, test, ArchUnit, or verify in a Java workspace and return structured diagnostics.",
                    "inputSchema", Map.of(
                        "type", "object",
                        "required", List.of("workspacePath"),
                        "properties", Map.of(
                            "workspacePath", Map.of("type", "string", "description", "Absolute path to Maven project root"),
                            "goal", Map.of("type", "string", "enum", List.of("COMPILE", "TEST", "ARCHUNIT_ONLY", "VERIFY")),
                            "testFilters", Map.of("type", "array", "items", Map.of("type", "string")),
                            "timeoutSeconds", Map.of("type", "integer")
                        )
                    )
                ))
            ));

            case "tools/call" -> executeToolCall(request);

            default -> A2AJsonRpcResponse.failure(
                request.id(), -32601, "Unsupported MCP method: " + request.method(), null
            );
        };
    }

    private A2AJsonRpcResponse executeToolCall(A2AJsonRpcRequest request) {
        try {
            Map<String, Object> params = request.params();
            String toolName = String.valueOf(params.get("name"));
            if (!"verify_maven_build".equals(toolName)) {
                return A2AJsonRpcResponse.failure(request.id(), -32602, "Unknown tool: " + toolName, null);
            }

            BuildVerificationRequest verifyReq = objectMapper.convertValue(
                params.get("arguments"), BuildVerificationRequest.class
            );
            BuildVerificationResult result = verificationPort.verify(verifyReq);
            String jsonResult = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(result);

            return A2AJsonRpcResponse.success(request.id(), Map.of(
                "content", List.of(Map.of("type", "text", "text", jsonResult)),
                "isError", !result.success()
            ));
        } catch (Exception e) {
            return A2AJsonRpcResponse.failure(request.id(), -32603, e.getMessage(), null);
        }
    }
}
