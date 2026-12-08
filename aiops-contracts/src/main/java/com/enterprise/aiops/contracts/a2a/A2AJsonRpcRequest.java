// A2AJsonRpcRequest.java
package com.enterprise.aiops.contracts.a2a;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record A2AJsonRpcRequest(
    String jsonrpc,               // "2.0"
    Object id,
    String method,                // e.g., "tasks/send", "message/send"
    Map<String, Object> params
) {
    public A2AJsonRpcRequest {
        if (jsonrpc == null || jsonrpc.isBlank()) {
            jsonrpc = "2.0";
        }
    }
}
