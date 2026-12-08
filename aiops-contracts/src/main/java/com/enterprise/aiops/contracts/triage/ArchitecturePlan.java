// ArchitecturePlan.java
package com.enterprise.aiops.contracts.triage;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ArchitecturePlan(
    String planId,
    String incidentFingerprint,
    String serviceName,
    String workspacePath,
    String summary,
    List<String> targetSourcePaths,
    List<String> architecturalConstraints,
    String rootCauseHypothesis
) {}
