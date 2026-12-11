package com.enterprise.aiops.orchestrator.service;

import com.enterprise.aiops.orchestrator.workflow.RemediationRequest;
import com.enterprise.aiops.orchestrator.workflow.RemediationWorkflow;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.temporal.api.common.v1.WorkflowExecution;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;

@Service
public class GovernanceWorkflowOrchestrator {

    public static final String TASK_QUEUE = "aiops-remediation-queue";

    private final WorkflowClient workflowClient;
    private final Tracer tracer;

    public GovernanceWorkflowOrchestrator(WorkflowClient workflowClient) {
        this.workflowClient = workflowClient;
        this.tracer = GlobalOpenTelemetry.getTracer("aiops-governance-coordinator");
    }

    public Map<String, Object> executeWorkflow(
            String requestedRunId,
            String repoDir,
            String goal,
            String targetSourcePath,
            String policyProfile) {

        RemediationRequest request = buildRequest(requestedRunId, repoDir, goal, targetSourcePath, policyProfile);
        RemediationWorkflow workflow = newWorkflowStub(request.runId());
        return workflow.remediate(request);
    }

    public String startWorkflowAsync(
            String requestedRunId,
            String repoDir,
            String goal,
            String targetSourcePath,
            String policyProfile) {

        RemediationRequest request = buildRequest(requestedRunId, repoDir, goal, targetSourcePath, policyProfile);
        RemediationWorkflow workflow = newWorkflowStub(request.runId());
        WorkflowExecution execution = WorkflowClient.start(workflow::remediate, request);
        return execution.getWorkflowId();
    }

    private RemediationRequest buildRequest(
            String requestedRunId,
            String repoDir,
            String goal,
            String targetSourcePath,
            String policyProfile) {

        String runId = (requestedRunId != null && !requestedRunId.isBlank())
                ? requestedRunId
                : "gov-" + UUID.randomUUID().toString().substring(0, 8);

        Span span = tracer.spanBuilder("governance.workflow.dispatch")
                .setAttribute("aiops.run_id", runId)
                .startSpan();
        String traceId;
        try {
            traceId = span.getSpanContext().getTraceId();
        } finally {
            span.end();
        }

        return new RemediationRequest(runId, traceId, repoDir, goal, targetSourcePath, policyProfile);
    }

    private RemediationWorkflow newWorkflowStub(String runId) {
        WorkflowOptions options = WorkflowOptions.newBuilder()
                .setTaskQueue(TASK_QUEUE)
                .setWorkflowId("remediation-" + runId)
                .build();
        return workflowClient.newWorkflowStub(RemediationWorkflow.class, options);
    }
}
