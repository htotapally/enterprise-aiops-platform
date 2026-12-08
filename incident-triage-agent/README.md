# Agent #3: `incident-triage-agent` (Autonomous Scout & Architecture Planner)

**Stack:** Java 21 · Spring Boot 3.4.3 · JavaParser · PostgreSQL (`metrics-postgres`) · Bifrost LLM Gateway · A2A Protocol v1.0 · MCP Server · OpenTelemetry / Langfuse

`incident-triage-agent` is the upstream **Discovery & Planning Agent** in the Enterprise AIOps Platform. It scans target Java/Spring repositories (`pom.xml`, ArchUnit guardrails, existing domain records/services, and canonical imports in `ast_canonical_imports`), deduplicates incidents via SHA-256 fingerprinting, synthesizes a multi-step `RefactorPlan` via Bifrost (with automatic OTLP tracing to **Langfuse**), and dispatches execution over **A2A v1.0** to `ast-code-transformer-agent` (Agent #2), which loops with `build-verifier-service` (Agent #1).

---

## 1. Prerequisites

Ensure the following services are running before starting `incident-triage-agent`:
- **PostgreSQL (`metrics-postgres`):** Reachable at `host.docker.internal:5433` (`microservice_metrics`, user `metrics_writer`). The `triage_incidents` table is created automatically on startup.
- **Bifrost Gateway:** Running on host port `18080` with configured providers (`gemini`, `groq`, `ollama`) and OTLP export to **Langfuse** enabled.
- **Agent #1 (`build-verifier-service`):** Running on internal port `8082` (host port `8087`).
- **Agent #2 (`ast-code-transformer-agent`):** Running on internal port `8080` (host port `8086`).

---

## 2. Build the Docker Image

Run from the monorepo root (`C:\Users\htota\mcp\enterprise-aiops-platform`):

```powershell
cd C:\Users\htota\mcp\enterprise-aiops-platform

# 1. Verify Maven compilation of aiops-contracts + incident-triage-agent
mvn -B -pl incident-triage-agent -am test-compile

# 2. Build the Docker image
docker build -f incident-triage-agent/Dockerfile -t enterprise-aiops/incident-triage-agent:latest .
```

*(Note: Ensure `incident-triage-agent/Dockerfile` copies `pom.xml`, `aiops-contracts/pom.xml`, `build-verifier-service/pom.xml`, and `incident-triage-agent/pom.xml` before `dependency:go-offline` so Maven's reactor POM resolves all active `<modules>`.)*

---

## 3. Run the Docker Container

Start `incident-triage-agent` on `ast-code-transformer-agent_default` and attach it to `mcp_default` and `aiops-governance-orchestrator_default` so Bifrost and sibling agents can communicate by container name:

```powershell
\$bifrostUrl = "http://" + "host.docker.internal" + ":18080"

# Remove any existing container
docker rm -f incident-triage-agent 2>\$null

# Start container (use gemini/gemini-3.5-flash-lite for fast frontier planning, or ollama/qwen2.5-coder-14b-cpu:latest for local)
docker run -d `
  --name incident-triage-agent `
  --network ast-code-transformer-agent_default `
  --add-host host.docker.internal:host-gateway `
  -p 8088:8088 `
  -v C:/Users/htota/mcp/spring-di-refactor-slice:/repos/spring-di-refactor-slice `
  -e SERVER_PORT=8088 `
  -e PLANNER_PUBLIC_BASE_URL=http://incident-triage-agent:8088 `
  -e PLANNER_ALLOWED_ROOTS=/repos,/workspaces,/tmp `
  -e POSTGRES_URL=jdbc:postgresql://host.docker.internal:5433/microservice_metrics `
  -e POSTGRES_USER=metrics_writer `
  -e POSTGRES_PASSWORD=writer_pass `
  -e BIFROST_BASE_URL=\$bifrostUrl `
  -e PLANNER_MODEL=gemini/gemini-3.5-flash-lite `
  -e PLANNER_TIMEOUT_SECONDS=600 `
  -e TRANSFORMER_A2A_URL=http://ast-code-transformer-agent:8080/a2a `
  -e TRANSFORMER_TIMEOUT_SECONDS=1800 `
  -e OTEL_EXPORTER_OTLP_TRACES_ENDPOINT=http://docker.internal `
  enterprise-aiops/incident-triage-agent:latest

# Attach sibling Docker networks
docker network connect mcp_default incident-triage-agent
docker network connect aiops-governance-orchestrator_default incident-triage-agent
```

Check startup logs:
```powershell
docker logs -f incident-triage-agent
```
---

## 4. Verify Health, A2A Card & MCP Server

```powershell
# 1. Spring Boot Actuator Health
Invoke-RestMethod -Uri "http://localhost:8088/actuator/health"

# 2. A2A v1.0 Agent Card Discovery
Invoke-RestMethod -Uri "http://localhost:8088/.well-known/agent.json" | ConvertTo-Json -Depth 5

# 3. MCP Server Tool Discovery (POST /mcp)
Invoke-RestMethod `
  -Uri "http://localhost:8088/mcp" `
  -Method Post `
  -ContentType "application/json" `
  -Body '{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}' | ConvertTo-Json -Depth 6
```

---

## 5. Run End-to-End Tests

### Step 0: Reset the Target Repository
Before running tests, reset `spring-di-refactor-slice` to its clean legacy state:

```powershell
cd C:\Users\htota\mcp\spring-di-refactor-slice
git checkout -- .
git clean -fd
```

---

### Test 1: Dry-Run Plan Synthesis (`POST /api/planner/synthesize`)
Scans `/repos/spring-di-refactor-slice` with priority focus on the `targetSourcePath` spaghetti location, inspects `ArchitectureGuardrailTest.java` and `OrderSummary`, and returns the generated `RefactorPlan` JSON without modifying files:

```powershell
\$planReq = @{
    repoDir          = "/repos/spring-di-refactor-slice"
    targetSourcePath = "src/main/java/com/example/demo/legacy/LegacyOrderReportService.java"
    goal             = "Refactor legacy Spring DI and JDBC anti-patterns in LegacyOrderReportService and OrderService to constructor-injected @Repository and pass ArchitectureGuardrailTest"
} | ConvertTo-Json

\$plan = Invoke-RestMethod `
    -Uri "http://localhost:8088/api/planner/synthesize" `
    -Method Post `
    -ContentType "application/json" `
    -TimeoutSec 600 `
    -Body $planReq

$plan | ConvertTo-Json -Depth 10
```

**Expected Output:**
- **Step 1 (`gate: "compile"`):** Targets `OrderRepository.java`, `LegacyOrderReportService.java`, and `OrderService.java`.
- **Step 2 (`gate: "test"`):** Targets `OrderServiceTest.java` (validates both JUnit 5 tests and `ArchitectureGuardrailTest`).
- **Langfuse:** The LLM prompt, model latency, token usage, and generated JSON appear automatically in your Langfuse trace dashboard via Bifrost OTLP.

---

### Test 2: Full Autonomous Plan + A2A Execution (`POST /api/triage/plan-and-execute`)
Synthesizes the `RefactorPlan`, records the SHA-256 incident fingerprint in `metrics-postgres.triage_incidents`, and dispatches A2A `SendMessage` (with W3C `traceparent` header) to `ast-code-transformer-agent`:

```powershell
$execReq = @{
    taskId           = "refactor-spring-di-auto-001"
    serviceName      = "spring-di-refactor-slice"
    repoDir          = "/repos/spring-di-refactor-slice"
    goal             = "Refactor legacy Spring DI and JDBC anti-patterns in LegacyOrderReportService and OrderService to constructor-injected @Repository and pass ArchitectureGuardrailTest"
    rootException    = "ArchitectureGuardrailViolation"
    targetSourcePath = "src/main/java/com/example/demo/legacy/LegacyOrderReportService.java"
    forceReplan      = $true
} | ConvertTo-Json

$result = Invoke-RestMethod `
    -Uri "http://localhost:8088/api/triage/plan-and-execute" `
    -Method Post `
    -ContentType "application/json" `
    -TimeoutSec 1800 `
    -Body \$execReq

\$result | ConvertTo-Json -Depth 10

# Verify locally with Maven
cd C:\Users\htota\mcp\spring-di-refactor-slice
mvn test
```
---

### Test 3: Autonomous OTLP `ERROR` Log Trigger (`POST /v1/logs`)
Simulates an OpenTelemetry Collector forwarding a production `ERROR` log record:

```powershell
$otlpLog = @{
    resourceLogs = @(
        @{
            resource = @{
                attributes = @(
                    @{ key = "service.name"; value = @{ stringValue = "spring-di-refactor-slice" } },
                    @{ key = "repo.dir"; value = @{ stringValue = "/repos/spring-di-refactor-slice" } }
                )
            }
            scopeLogs = @(
                @{
                    logRecords = @(
                        @{
                            severityText   = "ERROR"
                            severityNumber = 17
                            body           = @{ stringValue = "SQLException in LegacyOrderReportService.getOrdersByRegion: direct DriverManager usage violates ArchUnit rules" }
                            attributes     = @(
                                @{ key = "exception.type"; value = @{ stringValue = "java.sql.SQLException" } },
                                @{ key = "code.filepath"; value = @{ stringValue = "src/main/java/com/example/demo/legacy/LegacyOrderReportService.java" } }
                            )
                        }
                    )
                }
            )
        }
    )
} | ConvertTo-Json -Depth 10

Invoke-RestMethod `
    -Uri "http://localhost:8088/v1/logs" `
    -Method Post `
    -ContentType "application/json" `
    -TimeoutSec 1800 `
    -Body \$otlpLog | ConvertTo-Json -Depth 10
```

*(Sending an identical log payload a second time returns `DEDUPLICATED` via SHA-256 fingerprint matching in `triage_incidents`.)*

---

### Test 4: MCP Tool Call (`POST /mcp` -> `synthesize_refactor_plan`)
Tests calling the Planner directly through the Model Context Protocol (MCP):

```powershell
\$mcpCall = @{
    jsonrpc = "2.0"
    id      = 2
    method  = "tools/call"
    params  = @{
        name      = "synthesize_refactor_plan"
        arguments = @{
            repoDir = "/repos/spring-di-refactor-slice"
            goal    = "Refactor legacy Spring DI and JDBC anti-patterns to constructor-injected @Repository and pass ArchitectureGuardrailTest"
        }
    }
} | ConvertTo-Json -Depth 6

Invoke-RestMethod `
    -Uri "http://localhost:8088/mcp" `
    -Method Post `
    -ContentType "application/json" `
    -TimeoutSec 600 `
    -Body $mcpCall | ConvertTo-Json -Depth 10
```

---

### Test 5: A2A v1.0 JSON-RPC Invocation (`POST /a2a`)
Invokes `incident-triage-agent` via standard A2A v1.0 `SendMessage`:

```powershell
$a2aRequest = @{
    jsonrpc = "2.0"
    id      = "triage-a2a-001"
    method  = "SendMessage"
    params  = @{
        message = @{
            messageId = "msg-triage-001"
            role      = "user"
            parts     = @(
                @{
                    data = @{
                        repoDir = "/repos/spring-di-refactor-slice"
                        goal    = "Refactor legacy Spring DI and JDBC anti-patterns to constructor-injected @Repository and pass ArchitectureGuardrailTest"
                        execute = $false
                    }
                }
            )
        }
    }
} | ConvertTo-Json -Depth 10

Invoke-RestMethod `
    -Uri "http://localhost:8088/a2a" `
    -Method Post `
    -Headers @{ "A2A-Version" = "1.0" } `
    -ContentType "application/json" `
    -TimeoutSec 600 `
    -Body $a2aRequest | ConvertTo-Json -Depth 10
```

---

## 6. Troubleshooting

| Symptom | Cause | Fix |
| :--- | :--- | :--- |
| `could not auto resolve a provider` (400 from Bifrost) | Model prefix does not match a configured Bifrost provider | Use `gemini/gemini-3.5-flash-lite` or `ollama/qwen2.5-coder-14b-cpu:latest` (not `nimo/...`). |
| `UnknownHostException` calling Bifrost | Missing `host.` prefix or `:18080` port in `BIFROST_BASE_URL` | Ensure `BIFROST_BASE_URL` points to `host.docker.internal` on port `18080` with `--add-host host.docker.internal:host-gateway`. |
| `Child module ... does not exist` during `docker build` | Maven reactor POM checks all `<module>` entries | Copy every active module's `pom.xml` in `Dockerfile` before `mvn dependency:go-offline`. |
| `DEDUPLICATED` response on repeated test runs | SHA-256 fingerprint already recorded in `triage_incidents` | Set `"forceReplan": true` in `/api/triage/plan-and-execute`. |
