package com.enterprise.aiops.orchestrator.workflow;

import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

import java.util.Map;

@WorkflowInterface
public interface RemediationWorkflow {

    @WorkflowMethod
    Map<String, Object> remediate(RemediationRequest request);
}
