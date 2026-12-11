package com.enterprise.aiops.orchestrator.workflow;

import com.enterprise.aiops.orchestrator.client.DownstreamAgentClients;
import com.enterprise.aiops.orchestrator.policy.GovernancePolicyEngine;
import com.enterprise.aiops.orchestrator.service.GovernanceAuditRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.temporal.spring.boot.ActivityImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
@ActivityImpl(taskQueues = "aiops-remediation-queue")
public class RemediationActivitiesImpl implements RemediationActivities {

    private static final Logger log = LoggerFactory.getLogger(RemediationActivitiesImpl.class);

    private final DownstreamAgentClients clients;
    private final GovernanceAuditRepository auditRepo;
    private final GovernancePolicyEngine policyEngine;
    private final ObjectMapper objectMapper;
    private final Tracer tracer;

    public RemediationActivitiesImpl(
            DownstreamAgentClients clients,
            GovernanceAuditRepository auditRepo,
            GovernancePolicyEngine policyEngine,
            ObjectMapper objectMapper) {
        this.clients = clients;
        this.auditRepo = auditRepo;
        this.policyEngine = policyEngine;
        this.objectMapper = objectMapper;
        this.tracer = GlobalOpenTelemetry.getTracer("aiops-governance-coordinator");
    }

    @Override
    public void recordWorkflowStart(RemediationRequest request) {
        log.info("[TEMPORAL][START] runId={} traceId={} repo={} policy={}",
                request.runId(), request.traceId(), request.repoDir(), request.policyProfile());
        auditRepo.recordStart(request.runId(), request.traceId(), request.repoDir(), request.goal());
    }

    @Override
    public DownstreamAgentClients.GateOutcome runBaselineGate(String repoDir) {
        try {
            return clients.callBuildVerifier(repoDir, "TEST");
        } catch (Exception e) {
            throw new RuntimeException("Stage 1 baseline verification failed for " + repoDir, e);
        }
    }

    @Override
    public String synthesizePlan(
            String runId,
            String traceId,
            String repoDir,
            String enrichedGoal,
            String targetSourcePath) {
        Span span = startLinkedSpan("temporal.activity.synthesize_plan", traceId, runId);
        try (Scope ignored = span.makeCurrent()) {
            JsonNode plan = clients.callPlannerAgent(runId, repoDir, enrichedGoal, targetSourcePath);
            return objectMapper.writeValueAsString(plan);
        } catch (Exception e) {
            span.recordException(e);
            throw new RuntimeException("Stage 2 planner synthesis failed (will retry if transient): " + e.getMessage(), e);
        } finally {
            span.end();
        }
    }

    @Override
    public String executeTransformation(String runId, String traceId, String planJson) {
        Span span = startLinkedSpan("temporal.activity.ast_transform", traceId, runId);
        try (Scope ignored = span.makeCurrent()) {
            JsonNode planNode = objectMapper.readTree(planJson);
            JsonNode execution = clients.callTransformerAgent(runId, planNode);
            return objectMapper.writeValueAsString(execution);
        } catch (Exception e) {
            span.recordException(e);
            throw new RuntimeException("Stage 3 AST transformation failed: " + e.getMessage(), e);
        } finally {
            span.end();
        }
    }

    @Override
    public Map<String, Object> evaluatePolicyAndAudit(
            RemediationRequest request,
            DownstreamAgentClients.GateOutcome baseline,
            String planJson,
            String executionJson) {
        Span span = startLinkedSpan("temporal.activity.policy_gates", request.traceId(), request.runId());
        try (Scope ignored = span.makeCurrent()) {
            String repoDir = request.repoDir();

            DownstreamAgentClients.GateOutcome compileGate = clients.callBuildVerifier(repoDir, "COMPILE");

            DownstreamAgentClients.GateOutcome archUnitGate = compileGate.passed()
                    ? clients.callBuildVerifier(repoDir, "ARCHUNIT_ONLY")
                    : new DownstreamAgentClients.GateOutcome(
                            false, "ARCHUNIT_ONLY", compileGate.workspacePath(), "Skipped: mandatory COMPILE gate failed");

            DownstreamAgentClients.GateOutcome unitTestGate = compileGate.passed()
                    ? clients.callBuildVerifier(repoDir, "TEST")
                    : new DownstreamAgentClients.GateOutcome(
                            false, "TEST", compileGate.workspacePath(), "Skipped: mandatory COMPILE gate failed");

            GovernancePolicyEngine.PolicyDecision decision = policyEngine.evaluate(
                    request.policyProfile(),
                    new GovernancePolicyEngine.GateEvaluationInput(
                            compileGate.passed(),
                            archUnitGate.passed(),
                            unitTestGate.passed()
                    )
            );

            JsonNode learnedRule = null;
            if (decision.shouldTriggerLearning()) {
                List<String> failureNotes = new ArrayList<>();
                if (!compileGate.passed()) failureNotes.add("MANDATORY_COMPILE_FAILED:\n" + compileGate.diagnostics());
                if (compileGate.passed() && !archUnitGate.passed()) failureNotes.add("ARCHUNIT_FAILED:\n" + archUnitGate.diagnostics());
                if (compileGate.passed() && !unitTestGate.passed()) failureNotes.add("UNIT_TEST_FAILED:\n" + unitTestGate.diagnostics());

                String combinedDiagnostics = String.join("\n\n", failureNotes);
                if (combinedDiagnostics.length() > 3000) {
                    combinedDiagnostics = combinedDiagnostics.substring(0, 3000) + "\n...[truncated]";
                }
                learnedRule = clients.recordFailureObservation(repoDir, request.goal(), combinedDiagnostics);
            }

            Map<String, Object> report = new LinkedHashMap<>();
            report.put("runId", request.runId());
            report.put("traceId", request.traceId());
            report.put("verdict", decision.verdict());
            report.put("policyDecision", decision);
            report.put("baselineGate", baseline);
            report.put("plan", objectMapper.readTree(planJson));
            report.put("transformerResult", objectMapper.readTree(executionJson));
            report.put("compileGate", compileGate);
            report.put("archUnitGate", archUnitGate);
            report.put("unitTestGate", unitTestGate);
            if (learnedRule != null) {
                report.put("learnedRuleObservation", learnedRule);
            }

            auditRepo.recordCompletion(
                    request.runId(),
                    decision.verdict(),
                    baseline.passed(),
                    decision.accepted(),
                    objectMapper.writeValueAsString(report)
            );
            log.info("[TEMPORAL][DONE] runId={} traceId={} verdict={} score={}/100 ({})",
                    request.runId(), request.traceId(), decision.verdict(), decision.confidenceScore(), decision.rationale());
            return report;
        } catch (Exception e) {
            span.recordException(e);
            throw new RuntimeException("Stage 4 policy evaluation failed: " + e.getMessage(), e);
        } finally {
            span.end();
        }
    }

    private Span startLinkedSpan(String spanName, String traceId, String runId) {
        if (traceId != null && traceId.length() == 32 && !traceId.equals("00000000000000000000000000000000")) {
            SpanContext remoteCtx = SpanContext.createFromRemoteParent(
                    traceId,
                    "0000000000000001",
                    TraceFlags.getSampled(),
                    TraceState.getDefault()
            );
            return tracer.spanBuilder(spanName)
                    .setParent(Context.current().with(Span.wrap(remoteCtx)))
                    .setAttribute("aiops.run_id", runId)
                    .startSpan();
        }
        return tracer.spanBuilder(spanName)
                .setAttribute("aiops.run_id", runId)
                .startSpan();
    }
}
