// BuildVerificationResult.java
package com.enterprise.aiops.contracts.build;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record BuildVerificationResult(
    boolean success,
    BuildVerificationRequest.VerificationGoal executedGoal,
    long durationMs,
    int exitCode,
    List<CompilerDiagnostic> compilerErrors,
    List<TestFailureDetail> testFailures,
    String rawTailOutput
) {
    public BuildVerificationResult {
        compilerErrors = compilerErrors == null ? List.of() : List.copyOf(compilerErrors);
        testFailures = testFailures == null ? List.of() : List.copyOf(testFailures);
    }
}
