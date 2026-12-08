// RescueEpisode.java
package com.enterprise.aiops.contracts.triage;

import java.time.Instant;

public record RescueEpisode(
    String traceId,
    String taskId,
    String targetFile,
    String failedTier,
    String failedModel,
    String failureCategory,       // COMPILER_ERROR, ARCHUNIT_VIOLATION, TEST_FAILURE, SANITIZER_REJECT
    String rescuedByTier,
    String rescuedByModel,
    int attemptNumber,
    Instant recordedAt
) {}
