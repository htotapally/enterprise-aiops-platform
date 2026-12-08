// aiops-contracts/src/main/java/com/enterprise/aiops/contracts/triage/IncidentEvent.java
package com.enterprise.aiops.contracts.triage;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record IncidentEvent(
    String incidentId,
    String fingerprint,
    String serviceName,
    String repoDir,
    String rootException,
    String message,
    List<String> appCallChain,
    String targetSourcePath,
    Instant observedAt
) {}
