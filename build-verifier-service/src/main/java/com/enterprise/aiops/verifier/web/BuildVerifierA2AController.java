package com.enterprise.aiops.verifier.web;

import com.enterprise.aiops.contracts.a2a.A2AArtifact;
import com.enterprise.aiops.contracts.a2a.A2AJsonRpcRequest;
import com.enterprise.aiops.contracts.a2a.A2AJsonRpcResponse;
import com.enterprise.aiops.contracts.a2a.A2AMessage;
import com.enterprise.aiops.contracts.a2a.A2APart;
import com.enterprise.aiops.contracts.a2a.A2ATask;
import com.enterprise.aiops.contracts.a2a.A2ATaskState;
import com.enterprise.aiops.contracts.build.BuildVerificationPort;
import com.enterprise.aiops.contracts.build.BuildVerificationRequest;
import com.enterprise.aiops.contracts.build.BuildVerificationResult;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/a2a")
public class BuildVerifierA2AController {

    private final BuildVerificationPort verificationPort;
    private final ObjectMapper objectMapper;

    public BuildVerifierA2AController(BuildVerificationPort verificationPort, ObjectMapper objectMapper) {
        this.verificationPort = verificationPort;
        this.objectMapper = objectMapper;
    }

    @PostMapping
    public A2AJsonRpcResponse handleRpc(@RequestBody A2AJsonRpcRequest rpcRequest) {
        if (!"tasks/send".equals(rpcRequest.method()) && !"message/send".equals(rpcRequest.method())) {
            return A2AJsonRpcResponse.failure(
                rpcRequest.id(), -32601, "Method not found: " + rpcRequest.method(), null
            );
        }

        try {
            Map<String, Object> params = rpcRequest.params();
            String taskId = params != null && params.get("id") != null
                ? params.get("id").toString()
                : UUID.randomUUID().toString();
            String contextId = params != null && params.get("contextId") != null
                ? params.get("contextId").toString()
                : UUID.randomUUID().toString();

            BuildVerificationRequest verifyReq = extractRequest(params);
            BuildVerificationResult result = verificationPort.verify(verifyReq);

            Map<String, Object> resultMap = objectMapper.convertValue(result, new TypeReference<>() {});
            String summaryText = result.success()
                ? "Build verification PASSED (" + result.executedGoal() + ") in " + result.durationMs() + "ms."
                : "Build verification FAILED (" + result.compilerErrors().size() + " compiler errors, "
                  + result.testFailures().size() + " test failures).";

            A2ATask task = new A2ATask(
                taskId,
                contextId,
                A2ATaskState.TASK_STATE_COMPLETED,
                new A2AMessage("agent", List.of(A2APart.ofText(summaryText)), null),
                List.of(new A2AArtifact(
                    "build-verification-result",
                    "Structured Maven compiler, Surefire, and ArchUnit report",
                    List.of(A2APart.ofData(resultMap))
                )),
                Map.of("goal", verifyReq.goal().name(), "success", result.success()),
                Instant.now()
            );

            return A2AJsonRpcResponse.success(rpcRequest.id(), task);
        } catch (Exception e) {
            return A2AJsonRpcResponse.failure(
                rpcRequest.id(), -32603, "Verification execution error: " + e.getMessage(), null
            );
        }
    }

    @SuppressWarnings("unchecked")
    private BuildVerificationRequest extractRequest(Map<String, Object> params) {
        if (params == null) {
            throw new IllegalArgumentException("Missing params in A2A JSON-RPC request");
        }
        // Support direct payload under params.request OR standard A2A params.message.parts[].data
        if (params.containsKey("request")) {
            return objectMapper.convertValue(params.get("request"), BuildVerificationRequest.class);
        }
        Object messageObj = params.get("message");
        if (messageObj instanceof Map<?, ?> msgMap && msgMap.get("parts") instanceof List<?> parts) {
            for (Object partObj : parts) {
                if (partObj instanceof Map<?, ?> partMap && "data".equals(partMap.get("kind"))) {
                    return objectMapper.convertValue(partMap.get("data"), BuildVerificationRequest.class);
                }
            }
        }
        throw new IllegalArgumentException("No structured BuildVerificationRequest found in params.message.parts");
    }
}
