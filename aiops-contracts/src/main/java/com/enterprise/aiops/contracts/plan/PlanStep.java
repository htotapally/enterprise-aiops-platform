// aiops-contracts/src/main/java/com/enterprise/aiops/contracts/plan/PlanStep.java
package com.enterprise.aiops.contracts.plan;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record PlanStep(
    int step,
    String name,
    String gate,
    List<String> targets,
    Map<String, String> instructions
) {}
