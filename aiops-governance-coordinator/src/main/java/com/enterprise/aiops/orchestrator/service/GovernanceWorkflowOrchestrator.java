// aiops-governance-coordinator/src/main/java/com/enterprise/aiops/orchestrator/service/GovernanceWorkflowOrchestrator.java
package com.enterprise.aiops.orchestrator.service;

import com.enterprise.aiops.orchestrator.client.DownstreamAgentClients;
import com.enterprise.aiops.orchestrator.policy.GovernancePolicyEngine;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class GovernanceWorkflowOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(GovernanceWorkflowOrchestrator.class);

    private final DownstreamAgentClients clients;
    private final GovernanceAuditRepository auditRepo;
    private final GovernancePolicyEngine policyEngine;
    private final ObjectMapper objectMapper;
    private final Tracer tracer;

    public GovernanceWorkflowOrchestrator(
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

    public Map<String, Object> executeWorkflow(
            String requestedRunId,
            String repoDir,
            String goal,
            String targetSourcePath,
            String policyProfile) throws Exception {

        String runId = (requestedRunId != null && !requestedRunId.isBlank())
                ? requestedRunId
                : "gov-" + UUID.randomUUID().toString().substring(0, 8);

        Span rootSpan = tracer.spanBuilder("governance.workflow.execute")
                .setAttribute("aiops.run_id", runId)
                .setAttribute("aiops.repo_dir", repoDir)
                .startSpan();

        try (Scope ignored = rootSpan.makeCurrent()) {
            String traceId = rootSpan.getSpanContext().getTraceId();
            log.info("[GOVERNANCE][START] runId={} traceId={} repo={} policy={}",
                    runId, traceId, repoDir, policyProfile);
            auditRepo.recordStart(runId, traceId, repoDir, goal);

            // Stage 1: Baseline Gate via Agent #1 (build-verifier-service)
            DownstreamAgentClients.GateOutcome baseline = clients.callBuildVerifier(repoDir, "TEST");

            String enrichedGoal = goal;
            if (!baseline.passed()) {
                String diag = baseline.diagnostics();
                if (diag.length() > 2500) {
                    diag = diag.substring(0, 2500) + "\n...[truncated]";
                }
                enrichedGoal = goal + "\n\n=== LIVE BASELINE FAILURES ===\n" + diag;
            }

            // Stage 2: Plan Synthesis via Agent #3 (incident-triage-agent -> Bifrost -> Langfuse)
            JsonNode plan = clients.callPlannerAgent(runId, repoDir, enrichedGoal, targetSourcePath);

            // Stage 3: AST Code Transformation via Agent #2 (ast-code-transformer-agent)
            JsonNode execution = clients.callTransformerAgent(runId, plan);

            // Stage 4: Mandatory Compile Gate + Weighted Policy Evaluation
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
                    policyProfile,
                    new GovernancePolicyEngine.GateEvaluationInput(
                            compileGate.passed(),
                            archUnitGate.passed(),
                            unitTestGate.passed()
                    )
            );

            // Auto-feed any compile/ArchUnit/test failures back into planner_rule_catalog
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
                learnedRule = clients.recordFailureObservation(repoDir, goal, combinedDiagnostics);
            }

            Map<String, Object> report = new LinkedHashMap<>();
            report.put("runId", runId);
            report.put("traceId", traceId);
            report.put("verdict", decision.verdict());
            report.put("policyDecision", decision);
            report.put("baselineGate", baseline);
            report.put("plan", plan);
            report.put("transformerResult", execution);
            report.put("compileGate", compileGate);
            report.put("archUnitGate", archUnitGate);
            report.put("unitTestGate", unitTestGate);
            if (learnedRule != null) {
                report.put("learnedRuleObservation", learnedRule);
            }

            auditRepo.recordCompletion(
                    runId,
                    decision.verdict(),
                    baseline.passed(),
                    decision.accepted(),
                    objectMapper.writeValueAsString(report)
            );
            log.info("[GOVERNANCE][DONE] runId={} traceId={} verdict={} score={}/100 ({})",
                    runId, traceId, decision.verdict(), decision.confidenceScore(), decision.rationale());
            return report;
        } finally {
            rootSpan.end();
        }
    }
}
