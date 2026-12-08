// A2ATask.java
package com.enterprise.aiops.contracts.a2a;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record A2ATask(
    String id,
    String contextId,
    A2ATaskState state,
    A2AMessage statusMessage,
    List<A2AArtifact> artifacts,
    Map<String, Object> metadata,
    Instant updatedAt
) {}
