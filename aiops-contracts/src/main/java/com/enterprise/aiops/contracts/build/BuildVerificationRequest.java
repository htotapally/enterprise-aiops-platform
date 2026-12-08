// BuildVerificationRequest.java
package com.enterprise.aiops.contracts.build;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record BuildVerificationRequest(
    String workspacePath,
    VerificationGoal goal,
    List<String> testFilters,
    Integer timeoutSeconds,
    Map<String, String> envVars
) {
    public enum VerificationGoal {
        COMPILE,
        TEST,
        ARCHUNIT_ONLY,
        VERIFY
    }

    public BuildVerificationRequest {
        if (goal == null) {
            goal = VerificationGoal.TEST;
        }
        if (timeoutSeconds == null || timeoutSeconds <= 0) {
            timeoutSeconds = 120;
        }
        if (testFilters == null) {
            testFilters = List.of();
        }
        if (envVars == null) {
            envVars = Map.of();
        }
    }
}
