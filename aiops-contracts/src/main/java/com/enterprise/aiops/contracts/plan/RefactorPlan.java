// aiops-contracts/src/main/java/com/enterprise/aiops/contracts/plan/RefactorPlan.java
package com.enterprise.aiops.contracts.plan;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record RefactorPlan(
    String repoDir,
    String goal,
    List<PlanStep> steps
) {}
