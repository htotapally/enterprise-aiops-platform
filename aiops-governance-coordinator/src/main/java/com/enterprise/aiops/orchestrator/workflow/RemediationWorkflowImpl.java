package com.enterprise.aiops.orchestrator.workflow;

import com.enterprise.aiops.orchestrator.client.DownstreamAgentClients;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;

import java.time.Duration;
import java.util.Map;

@WorkflowImpl(taskQueues = "aiops-remediation-queue")
public class RemediationWorkflowImpl implements RemediationWorkflow {

    // Default options for fast/deterministic build & DB activities
    private final RemediationActivities defaultActivities = Workflow.newActivityStub(
            RemediationActivities.class,
            ActivityOptions.newBuilder()
                    .setStartToCloseTimeout(Duration.ofMinutes(10))
                    .setRetryOptions(RetryOptions.newBuilder()
                            .setInitialInterval(Duration.ofSeconds(2))
                            .setBackoffCoefficient(2.0)
                            .setMaximumAttempts(2)
                            .build())
                    .build()
    );

    // Stage 2 (Planner via Bifrost/Gemini) gets exponential backoff for transient 503/429s
    private final RemediationActivities plannerActivities = Workflow.newActivityStub(
            RemediationActivities.class,
            ActivityOptions.newBuilder()
                    .setStartToCloseTimeout(Duration.ofMinutes(5))
                    .setRetryOptions(RetryOptions.newBuilder()
                            .setInitialInterval(Duration.ofSeconds(3))
                            .setBackoffCoefficient(2.0)
                            .setMaximumInterval(Duration.ofSeconds(45))
                            .setMaximumAttempts(5)
                            .build())
                    .build()
    );

    // Stage 3 (AST Transformer with tiered LLM escalation) gets generous execution window
    private final RemediationActivities transformerActivities = Workflow.newActivityStub(
            RemediationActivities.class,
            ActivityOptions.newBuilder()
                    .setStartToCloseTimeout(Duration.ofMinutes(15))
                    .setRetryOptions(RetryOptions.newBuilder()
                            .setInitialInterval(Duration.ofSeconds(5))
                            .setBackoffCoefficient(2.0)
                            .setMaximumAttempts(3)
                            .build())
                    .build()
    );

    @Override
    public Map<String, Object> remediate(RemediationRequest request) {
        defaultActivities.recordWorkflowStart(request);

        // Stage 1: Baseline Gate via build-verifier-service
        DownstreamAgentClients.GateOutcome baseline =
                defaultActivities.runBaselineGate(request.repoDir());

        String enrichedGoal = request.goal();
        if (!baseline.passed()) {
            String diag = baseline.diagnostics();
            if (diag != null && diag.length() > 2500) {
                diag = diag.substring(0, 2500) + "\n...[truncated]";
            }
            enrichedGoal = request.goal() + "\n\n=== LIVE BASELINE FAILURES ===\n" + diag;
        }

        // Stage 2: Plan Synthesis via incident-triage-agent -> Bifrost -> Langfuse
        String planJson = plannerActivities.synthesizePlan(
                request.runId(),
                request.traceId(),
                request.repoDir(),
                enrichedGoal,
                request.targetSourcePath()
        );

        // Stage 3: AST Code Transformation via ast-code-transformer-agent
        String executionJson = transformerActivities.executeTransformation(
                request.runId(),
                request.traceId(),
                planJson
        );

        // Stage 4: Mandatory Compile Gate + Weighted Policy Evaluation + Rule Distillation
        return defaultActivities.evaluatePolicyAndAudit(
                request,
                baseline,
                planJson,
                executionJson
        );
    }
}
