# Agent #4: `aiops-governance-coordinator` (Aggregate Governance Coordinator)

**Stack:** Java 21 · Spring Boot 3.4.3 · Micrometer Tracing + OpenTelemetry OTLP · PostgreSQL (`metrics-postgres`) · A2A Protocol v1.0 · MCP Client · Langfuse

`aiops-governance-coordinator` is the top-level **Aggregate Supervisor Agent** in the Enterprise AIOps Platform. It contains zero domain scanning, LLM prompt engineering, or AST parsing logic—instead, it coordinates the three specialized worker agents over **A2A v1.0** and **MCP**, evaluates outcomes through a reusable **`GovernancePolicyEngine`**, feeds failure observations back into `incident-triage-agent` for closed-loop rule distillation, and propagates W3C `traceparent` headers so every sub-agent and Bifrost LLM generation links under a single unified **Langfuse** trace.

### Closed-Loop 4-Stage Workflow
1. **Stage 1 — Baseline Verification (`build-verifier-service` via MCP `verify_maven_build`):** Captures live compiler, JUnit, and ArchUnit failures before planning.
2. **Stage 2 — Grounded Plan Synthesis (`incident-triage-agent` via A2A `SendMessage`):** Passes the repository path, goal, `targetSourcePath`, and live baseline failures to synthesize a multi-step `RefactorPlan` using dynamic rules from `planner_rule_catalog`.
3. **Stage 3 — AST Code Transformation (`ast-code-transformer-agent` via A2A `SendMessage`):** Executes the multi-step plan with `<20 ms` pre-compile ArchUnit AST guardrails (`PreCompileArchAstGuardrail`) and tiered self-healing (`edge` -> `heavy` -> `frontier`).
4. **Stage 4 — Graded Policy Gate & Closed-Loop Learning (`GovernancePolicyEngine`):**
   - Evaluates **Mandatory Compilation (`50` pts, hard gate)** + **ArchUnit (`30` pts)** + **Unit Tests (`20` pts)** against a PostgreSQL policy profile (`default-learning`, `archunit-enforced`, or `strict-prod`).
   - Persists the audit verdict (`APPROVED_FULL`, `APPROVED_PROVISIONAL`, or `REJECTED_FAILED`) in `governance_runs`.
   - Automatically sends any failing gate diagnostics to `POST http://incident-triage-agent:8088/api/planner/observations` so the planner's rule catalog continuously improves.

---

## 1. Prerequisites

Ensure the downstream agents and infrastructure services are running:
- **PostgreSQL (`metrics-postgres`):** Reachable at `host.docker.internal:5433` (`microservice_metrics`, user `metrics_writer`).
- **Bifrost Gateway + Langfuse:** Bifrost running on host port `18080` with OTLP trace export to Langfuse active.
- **Agent #1 (`build-verifier-service`):** Running on internal port `8082` (host `8087`).
- **Agent #2 (`ast-code-transformer-agent`):** Running on internal port `8080` (host `8086`).
- **Agent #3 (`incident-triage-agent`):** Running on internal port `8088` (host `8088`) with `micrometer-tracing-bridge-otel` enabled.

---

## 2. Build the Docker Image

Run from the monorepo root (`C:\Users\htota\mcp\enterprise-aiops-platform`):

```powershell
cd C:\Users\htota\mcp\enterprise-aiops-platform

# 1. Verify Maven compilation of aiops-contracts + aiops-governance-coordinator
mvn -B -pl aiops-governance-coordinator -am test-compile

# 2. Build the Docker image
docker build -f aiops-governance-coordinator/Dockerfile -t enterprise-aiops/aiops-governance-coordinator:latest .
```

---

## 3. Run the Docker Container

Start `aiops-governance-coordinator` on port `8089` and attach all sibling Docker networks (`ast-code-transformer-agent_default`, `mcp_default`, `aiops-governance-orchestrator_default`):

```powershell
$otelEndpoint = "http://" + "host.docker.internal" + ":4318/v1/traces"

docker rm -f aiops-governance-coordinator 2>$null

docker run -d `
  --name aiops-governance-coordinator `
  --network ast-code-transformer-agent_default `
  --add-host host.docker.internal:host-gateway `
  -p 8089:8089 `
  -e SERVER_PORT=8089 `
  -e COORDINATOR_PUBLIC_BASE_URL=http://aiops-governance-coordinator:8089 `
  -e POSTGRES_URL=jdbc:postgresql://host.docker.internal:5433/microservice_metrics `
  -e POSTGRES_USER=metrics_writer `
  -e POSTGRES_PASSWORD=writer_pass `
  -e VERIFIER_MCP_URL=http://build-verifier-service:8082/mcp `
  -e PLANNER_A2A_URL=http://incident-triage-agent:8088/a2a `
  -e PLANNER_BASE_URL=http://incident-triage-agent:8088 `
  -e TRANSFORMER_A2A_URL=http://ast-code-transformer-agent:8080/a2a `
  -e OTEL_SERVICE_NAME=aiops-governance-coordinator `
  -e OTEL_EXPORTER_OTLP_TRACES_ENDPOINT=$otelEndpoint `
  enterprise-aiops/aiops-governance-coordinator:latest

# Attach sibling networks
docker network connect mcp_default aiops-governance-coordinator
docker network connect aiops-governance-orchestrator_default aiops-governance-coordinator

# Stream startup logs
docker logs -f --tail 30 aiops-governance-coordinator
```

---

## 4. Verify Health, A2A Card & Seeded Governance Policies

```powershell
# 1. Actuator health check
Invoke-RestMethod -Uri "http://localhost:8089/actuator/health"

# 2. A2A v1.0 Agent Card discovery
Invoke-RestMethod -Uri "http://localhost:8089/.well-known/agent.json" | ConvertTo-Json -Depth 5

# 3. Inspect seeded ratcheting policy profiles (default-learning, archunit-enforced, strict-prod)
Invoke-RestMethod -Uri "http://localhost:8089/api/governance/policies" | ConvertTo-Json -Depth 5
```
---

## 5. Register in Bifrost (`http://localhost:18080`)

1. Open **Bifrost UI** (`http://localhost:18080`) -> **Agents -> A2A** -> **Add A2A Agent**.
2. Enter:
   - **Name:** `aiops-governance-coordinator`
   - **Agent Card URL:** `http://aiops-governance-coordinator:8089/.well-known/agent.json`
3. Click **Fetch** and **Save**. Bifrost exposes the proxy endpoint at `http://localhost:18080/agents/a2a/aiops-governance-coordinator/json-rpc`.

---

## 6. Run End-to-End Remediation Tests

### Step 0: Reset the Target Repository
Before running the full loop, reset `spring-di-refactor-slice` to its clean legacy state:

```powershell
cd C:\Users\htota\mcp\spring-di-refactor-slice
git checkout -- .
git clean -fd
```

---

### Test 1: Direct REST Execution (`POST /api/governance/execute`)
Runs all 4 stages (Baseline Gate -> Planner -> Transformer -> Graded Policy Gates) and returns the complete audit report including the OpenTelemetry `traceId`:

```powershell
$req = @{
    runId            = "governance-run-001"
    repoDir          = "/repos/spring-di-refactor-slice"
    targetSourcePath = "src/main/java/com/example/demo/legacy/LegacyOrderReportService.java"
    policyProfile    = "default-learning"
    goal             = "Refactor legacy Spring DI and JDBC anti-patterns in LegacyOrderReportService and OrderService to constructor-injected @Repository and pass ArchitectureGuardrailTest"
} | ConvertTo-Json

$report = Invoke-RestMethod `
    -Uri "http://localhost:8089/api/governance/execute" `
    -Method Post `
    -ContentType "application/json" `
    -TimeoutSec 1800 `
    -Body $req

Write-Host "Verdict: $($report.verdict)"
Write-Host "Confidence Score: $($report.policyDecision.confidenceScore)/100"
Write-Host "Unified Langfuse Trace ID: $($report.traceId)"
$report.policyDecision | ConvertTo-Json -Depth 5
```

**Expected Verdicts:**
- `APPROVED_FULL` (`100/100`): Compilation + ArchUnit + Unit Tests all passed.
- `APPROVED_PROVISIONAL` (`50–80/100` under `default-learning`): Mandatory compilation passed; optional ArchUnit/test failures were automatically sent to `incident-triage-agent` (`planner_rule_catalog`) for rule distillation.
- `REJECTED_FAILED` (`0/100`): Mandatory compilation failed or score fell below `minAcceptScore`.

---

### Test 2: A2A v1.0 Execution via Bifrost Gateway

```powershell
$a2aReq = @{
    jsonrpc = "2.0"
    id      = "bifrost-gov-001"
    method  = "SendMessage"
    params  = @{
        message = @{
            messageId = "msg-gov-001"
            role      = "user"
            parts     = @(
                @{
                    data = @{
                        repoDir          = "/repos/spring-di-refactor-slice"
                        targetSourcePath = "src/main/java/com/example/demo/legacy/LegacyOrderReportService.java"
                        policyProfile    = "default-learning"
                        goal             = "Refactor legacy Spring DI and JDBC anti-patterns in LegacyOrderReportService and OrderService to constructor-injected @Repository and pass ArchitectureGuardrailTest"
                    }
                }
            )
        }
    }
} | ConvertTo-Json -Depth 10

$a2aResp = Invoke-RestMethod `
    -Uri "http://localhost:18080/agents/a2a/aiops-governance-coordinator/json-rpc" `
    -Method Post `
    -Headers @{ "A2A-Version" = "1.0" } `
    -ContentType "application/json" `
    -TimeoutSec 1800 `
    -Body $a2aReq

$a2aResp | ConvertTo-Json -Depth 10
```

---

## 7. View Unified Multi-Agent Traces in Langfuse

1. Copy the **`traceId`** returned in `$report.traceId` (or printed in `docker logs aiops-governance-coordinator` under `[GOVERNANCE][START] runId=... traceId=...`).
2. Open **Langfuse UI** -> **Traces** and paste that exact `traceId` into the search bar.
3. Expand the trace waterfall to inspect:
   - **Root Span (`aiops-governance-coordinator`):** `governance.workflow.execute`
   - **Child Span (`build-verifier-service`):** Baseline `verify_maven_build` MCP call
   - **Child Span (`incident-triage-agent` -> Bifrost):** Planner prompt (`gemini/gemini-3.5-flash-lite`), token usage, and generated `RefactorPlan`
   - **Child Span (`ast-code-transformer-agent` -> Bifrost):** Per-file AST generation spans (`edge` / `heavy` / `frontier`) and inner `buildverifier` retries
   - **Child Span (`build-verifier-service`):** Final `COMPILE`, `ARCHUNIT_ONLY`, and `TEST` verification gates

---

## 8. Query Governance Runs & Policy Profiles (`metrics-postgres`)

```sql
-- Inspect recent governed remediation runs
SELECT run_id, trace_id, status, baseline_passed, final_passed, created_at, completed_at
FROM governance_runs
ORDER BY created_at DESC
LIMIT 10;

-- Inspect ratcheting policy profiles
SELECT profile_name, require_compile, require_archunit, require_unit_tests, min_accept_score, auto_learn_on_partial
FROM governance_policies
ORDER BY min_accept_score ASC;
```

---

## 9. Troubleshooting

| Symptom | Cause | Fix |
| :--- | :--- | :--- |
| `UnknownHostException: incident-triage-agent` or `ast-code-transformer-agent` | Container not attached to all Docker networks | Run `docker network connect mcp_default aiops-governance-coordinator` and `docker network connect aiops-governance-orchestrator_default aiops-governance-coordinator`. |
| `Invalid endpoint, must start with http:// or https://:` on startup | `\(otelEndpoint` variable was empty in PowerShell \vert{} Define `\)otelEndpoint = "http://" + "host.docker.internal" + ":4318/v1/traces"` before running `docker run`. |
| `NoClassDefFoundError: EventLoggerProvider` on startup | Conflicting `opentelemetry-spring-boot-starter` dependency | Use Spring Boot's native `micrometer-tracing-bridge-otel` + `opentelemetry-exporter-otlp` in `pom.xml`. |
| Agent Card `url` shows `aiops-governance-orchestrator:8089` | `COORDINATOR_PUBLIC_BASE_URL` env var not passed | Pass `-e COORDINATOR_PUBLIC_BASE_URL=http://aiops-governance-coordinator:8089` in `docker run` and update `application.yml`. |
