package com.enterprise.aiops.orchestrator.workflow;

import com.enterprise.aiops.orchestrator.client.DownstreamAgentClients;
import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;

import java.util.Map;

@ActivityInterface
public interface RemediationActivities {

    @ActivityMethod
    void recordWorkflowStart(RemediationRequest request);

    @ActivityMethod
    DownstreamAgentClients.GateOutcome runBaselineGate(String repoDir);

    @ActivityMethod
    String synthesizePlan(String runId, String traceId, String repoDir, String enrichedGoal, String targetSourcePath);

    @ActivityMethod
    String executeTransformation(String runId, String traceId, String planJson);

    @ActivityMethod
    Map<String, Object> evaluatePolicyAndAudit(
            RemediationRequest request,
            DownstreamAgentClients.GateOutcome baseline,
            String planJson,
            String executionJson
    );
}
