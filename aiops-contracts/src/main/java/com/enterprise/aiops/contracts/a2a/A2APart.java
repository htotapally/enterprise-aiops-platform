// A2APart.java
package com.enterprise.aiops.contracts.a2a;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record A2APart(
    String kind,                  // "text" or "data"
    String text,                  // Populated when kind == "text"
    Map<String, Object> data      // Populated when kind == "data" (structured JSON payload)
) {
    public static A2APart ofText(String text) {
        return new A2APart("text", text, null);
    }

    public static A2APart ofData(Map<String, Object> data) {
        return new A2APart("data", null, data);
    }
}
