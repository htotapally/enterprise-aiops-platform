// A2AArtifact.java
package com.enterprise.aiops.contracts.a2a;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record A2AArtifact(
    String name,
    String description,
    List<A2APart> parts
) {}
