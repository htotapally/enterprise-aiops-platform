// A2AJsonRpcResponse.java
package com.enterprise.aiops.contracts.a2a;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record A2AJsonRpcResponse(
    String jsonrpc,
    Object id,
    Object result,
    JsonRpcError error
) {
    public record JsonRpcError(int code, String message, Object data) {}

    public static A2AJsonRpcResponse success(Object id, Object result) {
        return new A2AJsonRpcResponse("2.0", id, result, null);
    }

    public static A2AJsonRpcResponse failure(Object id, int code, String message, Object data) {
        return new A2AJsonRpcResponse("2.0", id, null, new JsonRpcError(code, message, data));
    }
}
