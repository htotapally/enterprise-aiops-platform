// A2AMessage.java
package com.enterprise.aiops.contracts.a2a;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record A2AMessage(
    String role,                  // "user" or "agent"
    List<A2APart> parts,
    Map<String, Object> metadata
) {}
