
Morning Handoff Context — Enterprise AIOps Platform (Temporal Integration)


1. What Is Already Built & Verified Running

• 4-Agent Governance Control Plane (Java 21 / Spring Boot 3.4):
	• aiops-governance-coordinator (:8089) — Uses externalized config/agent-registry.json (AgentRegistry bean in RestClientConfig.java, mounted read-only at /app/config/agent-registry.json) and enforces ratcheting PostgreSQL policy gates (strict-prod = 100/100: Compile 50 + ArchUnit 30 + JUnit 5 20). Verified 100/100 APPROVED_FULL.
	• incident-triage-agent (:8088) — Synthesizes RefactorPlan via Bifrost (:18080) using 16 prioritized rules in planner_rule_catalog (including PLAN-12..15 for Java record / DTO NullPointerException refactoring) and distills failure observations via RuleDistillationService.
	• ast-code-transformer-agent (:8080) — Executes multi-step transformations with LanguageLevel.JAVA_21 JavaParser pre-compile AST guardrails (PreCompileArchAstGuardrail) and tiered LLM escalation (edge → heavy → frontier).
	• build-verifier-service (:8082) — MCP build/ArchUnit/JUnit runner (also reachable via Bifrost MCP gateway at http://mcp-bifrost-gateway:8080/mcp/buildverifier).
• Event-Driven Streaming & Deduplication Ingress (docker-compose.kafka.yml):
	• aiops-vector-shipper (timberio/vector) → aiops-kafka (prod.app.exceptions) → aiops-incident-ingress (incident-ingress-worker/app.py) deduplicating stack traces by SHA-256 fingerprint into metrics-postgres:5433 (public.triage_incidents).
• Observability: Unified W3C traceparent tracing across all agents and Bifrost into Langfuse (:3000).

2. Tomorrow Morning's First Steps (Temporal Workflow Integration)

1. Before Starting: Commit & push today's clean changes across enterprise-aiops-platform, ast-code-transformer-agent, and spring-di-refactor-slice to GitHub.
2. Start Temporal Server + Web UI (docker-compose.temporal.yml):
	• Container aiops-temporal (temporalio/temporal:latest server start-dev) exposing gRPC on 7233 and Web UI on 8233 (attached to aiops-governance-orchestrator_default).
3. Refactor GovernanceWorkflowOrchestrator into a Durable Temporal Workflow (aiops-governance-coordinator):
	• Add io.temporal:temporal-spring-boot-starter to aiops-governance-coordinator/pom.xml.
	• Define @WorkflowInterface RemediationWorkflow + @ActivityInterface RemediationActivities (wrapping Stage 1 Baseline Verification, Stage 2 incident-triage-agent with exponential retry on transient Gemini 503s, Stage 3 ast-code-transformer-agent, and Stage 4 Policy Gates + RuleDistillationService).
4. Upgrade aiops-incident-ingress (incident-ingress-worker/app.py):
	• Replace synchronous HTTP requests.post(..., timeout=300) with non-blocking temporalio Python client start_workflow("RemediationWorkflow", ...) on task queue aiops-remediation-queue.
