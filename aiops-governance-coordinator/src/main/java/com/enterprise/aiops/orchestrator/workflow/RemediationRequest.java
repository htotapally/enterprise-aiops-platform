package com.enterprise.aiops.orchestrator.workflow;

public record RemediationRequest(
        String runId,
        String traceId,
        String repoDir,
        String goal,
        String targetSourcePath,
        String policyProfile
) {}
