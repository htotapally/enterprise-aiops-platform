# Agent #3: `incident-triage-agent` (Multi-Language Autonomous Scout & Architecture Planner)

**Stack:** Java 21 · Spring Boot 3.4.3 · JavaParser · .NET 10 / C# Blueprint Scanner · PostgreSQL (`metrics-postgres`) · Bifrost LLM Gateway · A2A Protocol v1.0 · MCP Server · OpenTelemetry / Langfuse

`incident-triage-agent` is the upstream **Discovery & Planning Agent** in the Enterprise AIOps Platform. It scans both **Java 21 / Spring Boot** (`pom.xml`, ArchUnit guardrails, canonical imports) and **.NET 10 / ASP.NET Core** (`*.csproj` / `*.sln`, `Program.cs`, middleware/endpoints) repositories, loads stack-specific rules from `planner_rule_catalog` (`java-spring` vs `dotnet-aspnet`), deduplicates incidents via SHA-256 fingerprinting, synthesizes a multi-step `RefactorPlan` via Bifrost (with OTLP tracing to **Langfuse**), and dispatches execution over **A2A v1.0** to `ast-code-transformer-agent` (Agent #2), which verifies via `build-verifier-service` (Agent #1).

---

## 1. What Was Built Across the Multi-Language Pipeline

1. **Dynamic Service & Repo Registry (`public.service_repo_registry` + Coordinator REST API):**
   - `POST /api/v1/registry/services`, `GET /api/v1/registry/services`, `DELETE /api/v1/registry/services/{serviceName}` on `aiops-governance-coordinator` (`:8089`).
   - Automatically translates Windows host paths (`C:\Users\htota\source\repos\...`, `C:\Users\htota\mcp\...`) to `/workspaces/...` and `/repos/...` and auto-detects `language` (`csharp`, `java`, `python`) and `build_tool` (`dotnet`, `maven`, `gradle`, `pytest`).
2. **Plugin-Based Kafka Incident Ingress (`aiops-incident-ingress`):**
   - Resolves service metadata dynamically from `public.service_repo_registry`, parses stack frames via `CSharpPlugin` and `JavaPlugin`, deduplicates in `public.triage_incidents`, and starts Temporal workflows on `aiops-remediation-queue`.
3. **Multi-Language Build & Test Verifier (`build-verifier-service` on `:8087`):**
   - Includes both **Java 21 / Maven** and **.NET 10 SDK**.
   - Auto-detects `*.csproj` / `*.sln` vs `pom.xml`, builds `.NET` projects into container-local `/tmp/dotnet-artifacts/...` (avoiding Windows NTFS locks), and parses structured `CSxxxx` / `MSBxxxx` compiler diagnostics.
4. **Stack-Aware Architecture Planner (`incident-triage-agent` on `:8088`):**
   - `RepoBlueprintScanner` auto-detects `.NET 10` (`*.csproj` / `*.sln`) vs `Java` (`pom.xml`), prioritizing `Program.cs`, `Infrastructure/`, `Endpoints/`, and `Security/`.
   - `PlanningRuleRepository` filters rules by `stack_tag` (`dotnet-aspnet` vs `java-spring`) and preserves repo-relative C# paths (`Program.cs`) without Java package prefixing.
5. **C# AST Validation & Invariant Guardrails (`ast-code-transformer-agent` on `:8086`):**
   - `AstCodeSanitizer.validateCSharp` validates balanced braces/parentheses/brackets and blocks conflict markers or omission stubs on `.cs` files.
   - `PreCompileArchAstGuardrail` enforces `.NET` invariants on `Program.cs` (preventing accidental removal of `AddInteractiveServerComponents`, `AddInteractiveServerRenderMode`, or `MapMcpRoutes`).
6. **Live .NET 10 Kafka Exception Sink (`cdot.web/Infrastructure/Telemetry/KafkaExceptionTelemetry.cs`):**
   - Non-blocking bounded `Channel<KafkaIncidentEvent>` + `KafkaExceptionPublisherWorker` (`Confluent.Kafka`) + `KafkaExceptionTelemetryMiddleware` publishing keyed events (`Key = "cdotweb"`) to `prod.app.exceptions`.

---

## 2. Prerequisites

- **PostgreSQL (`metrics-postgres`):** Reachable at `host.docker.internal:5433` (`microservice_metrics`, user `metrics_writer`).
- **Kafka (`aiops-kafka`):** Reachable on `localhost:9092` (host) and `aiops-kafka:29092` (Docker) with topic `prod.app.exceptions`.
- **Temporal (`aiops-temporal`):** Reachable on `aiops-temporal:7233` (Web UI `http://localhost:8233`, credentials `aiops-admin` / `Admin@12345`).
- **Keycloak (`aiops-keycloak`):** Reachable on `http://localhost:8180` (realm `aiops`).
- **Bifrost Gateway (`mcp-bifrost-gateway`):** Running on internal port `8080` / host port `18080` with `gemini`, `groq`, and `ollama` providers and OTLP export to **Langfuse**.
- **Agent #1 (`build-verifier-service`):** Port `8082` (host `8087`) with `/workspaces` & `/workspaces/source-repos` mounted.
- **Agent #2 (`ast-code-transformer-agent`):** Port `8080` (host `8086`) with `/workspaces` & `/workspaces/source-repos` mounted.
- **Agent #4 (`aiops-governance-coordinator`):** Port `8089` with `/workspaces` & `/workspaces/source-repos` mounted.

---

## 3. Build & Run `incident-triage-agent`

Run from `C:\Users\htota\mcp\enterprise-aiops-platform`:

```powershell
cd C:\Users\htota\mcp\enterprise-aiops-platform

mvn -B -pl incident-triage-agent -am test-compile
docker build -f incident-triage-agent/Dockerfile -t enterprise-aiops/incident-triage-agent:latest .

docker rm -f incident-triage-agent 2>$null

docker run -d `
  --name incident-triage-agent `
  --restart unless-stopped `
  --network aiops-governance-orchestrator_default `
  -p 8088:8088 `
  -v "C:/Users/htota/mcp:/workspaces" `
  -v "C:/Users/htota/source/repos:/workspaces/source-repos" `
  -v "C:/Users/htota/source/repos/TwoFaNET10:/repos/cdotweb" `
  -v "C:/Users/htota/mcp/spring-di-refactor-slice:/repos/spring-di-refactor-slice" `
  -e "SERVER_PORT=8088" `
  -e "PLANNER_PUBLIC_BASE_URL=http://incident-triage-agent:8088" `
  -e "PLANNER_ALLOWED_ROOTS=/repos,/workspaces,/tmp" `
  -e "PLANNER_MODEL=gemini/gemini-3.5-flash-lite" `
  -e "PLANNER_TIMEOUT_SECONDS=600" `
  -e "TRANSFORMER_A2A_URL=http://ast-code-transformer-agent:8080/a2a" `
  -e "TRANSFORMER_TIMEOUT_SECONDS=1800" `
  -e "BIFROST_BASE_URL=http://mcp-bifrost-gateway:8080" `
  -e "POSTGRES_URL=jdbc:postgresql://host.docker.internal:5433/microservice_metrics" `
  -e "POSTGRES_USER=metrics_writer" `
  -e "POSTGRES_PASSWORD=writer_pass" `
  -e "KEYCLOAK_JWKS_URI=http://aiops-keycloak:8080/realms/aiops/protocol/openid-connect/certs" `
  -e "OTEL_SERVICE_NAME=incident-triage-agent" `
  -e "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT=http://docker.internal" `
  enterprise-aiops/incident-triage-agent:latest

docker network connect ast-code-transformer-agent_default incident-triage-agent
docker network connect mcp_default incident-triage-agent
docker exec incident-triage-agent ln -sfn /workspaces/source-repos/TwoFaNET10/cdot.web /workspaces/cdotweb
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

## 5. Dynamic Service & Repository Onboarding (`POST /api/v1/registry/services`)

Any repository located under `C:\Users\htota\source\repos` or `C:\Users\htota\mcp` can be onboarded dynamically without SQL edits or container restarts:

```powershell
# 1. Obtain Keycloak M2M access token
$tokenResp = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8180/realms/aiops/protocol/openid-connect/token" `
  -ContentType "application/x-www-form-urlencoded" `
  -Body @{
      grant_type    = "client_credentials"
      client_id     = "aiops-governance-coordinator"
      client_secret = "coordinator-secret-change-me"
  }
$headers = @{ Authorization = "Bearer $($tokenResp.access_token)" }

# 2. Register or update a repository (auto-detects csharp/dotnet, java/maven, java/gradle, python/pytest)
$regBody = @{
    serviceName  = "cdotweb"
    hostRepoPath = "C:\Users\htota\source\repos\TwoFaNET10\cdot.web"
} | ConvertTo-Json

Invoke-RestMethod -Method Post -Uri "http://localhost:8089/api/v1/registry/services" -Headers $headers -ContentType "application/json" -Body $regBody

# 3. List all registered repositories
Invoke-RestMethod -Method Get -Uri "http://localhost:8089/api/v1/registry/services" -Headers $headers | ConvertTo-Json -Depth 4
```

---

## 6. End-to-End `.NET 10 / ASP.NET Core` Verification Tests

### Test A: Dry-Run `.NET 10` Plan Synthesis (`POST /api/planner/synthesize`)
Verifies `RepoBlueprintScanner` scans `.csproj` and `Program.cs`, filters `dotnet-aspnet` rules from `planner_rule_catalog`, and outputs clean repo-relative C# target paths:

```powershell
$dotnetPlanReq = @{
    repoDir          = "/workspaces/cdotweb"
    targetSourcePath = "Program.cs"
    goal             = "Remediate System.Net.CookieException in Program.cs by filtering for .AspNetCore. cookies and encoding values with Uri.EscapeDataString without altering Razor/Blazor or MCP routes."
} | ConvertTo-Json

$dotnetPlan = Invoke-RestMethod `
    -Uri "http://localhost:8088/api/planner/synthesize" `
    -Method Post `
    -ContentType "application/json" `
    -TimeoutSec 600 `
    -Body $dotnetPlanReq

$dotnetPlan | ConvertTo-Json -Depth 10
```

### Test B: Full Closed-Loop Kafka -> Temporal -> C# AST Remediation (`prod.app.exceptions`)
Publishes a keyed `cdotweb` exception event (or triggers `KafkaExceptionTelemetryMiddleware` in `cdot.web`), dispatching `aiops-remediation-queue` across all 4 agents:

```powershell
# 1. Clear prior deduplication record for cdotweb
docker exec -i metrics-postgres psql -U metrics_admin -d microservice_metrics -c "DELETE FROM public.triage_incidents WHERE service_name = 'cdotweb';"

# 2. Publish keyed exception event to prod.app.exceptions
$ts = (Get-Date).ToUniversalTime().ToString("yyyy-MM-ddTHH:mm:ssZ")
$payload = @{
    timestamp      = $ts
    service_name   = "cdotweb"
    environment    = "prod"
    severity       = "ERROR"
    exception_type = "System.DivideByZeroException"
    message        = "Attempted to divide by zero."
    stack_trace    = "System.DivideByZeroException: Attempted to divide by zero.`n   at Program.<>c.<<Main>$>b__0_0() in Program.cs:line 61"
} | ConvertTo-Json -Compress

"cdotweb|$payload" | docker exec -i aiops-kafka /opt/kafka/bin/kafka-console-producer.sh `
    --bootstrap-server localhost:9092 `
    --topic prod.app.exceptions `
    --property "parse.key=true" `
    --property "key.separator=|"

# 3. Monitor ingress, coordinator verdict (APPROVED_FULL 100/100), and resulting git diff
docker logs --tail 15 aiops-incident-ingress
docker logs --tail 20 aiops-governance-coordinator
git -C C:\Users\htota\source\repos\TwoFaNET10 diff cdot.web/Program.cs
```
---

## 7. Java 21 / Spring Boot End-to-End Tests

### Step 0: Reset the Java Target Repository
```powershell
cd C:\Users\htota\mcp\spring-di-refactor-slice
git checkout -- .
git clean -fd
```

### Test 1: Dry-Run Plan Synthesis (`POST /api/planner/synthesize`)
Scans `/repos/spring-di-refactor-slice`, inspects `ArchitectureGuardrailTest.java` and `OrderSummary`, and returns the generated `RefactorPlan` JSON without modifying files:

```powershell
$planReq = @{
    repoDir          = "/repos/spring-di-refactor-slice"
    targetSourcePath = "src/main/java/com/example/demo/legacy/LegacyOrderReportService.java"
    goal             = "Refactor legacy Spring DI and JDBC anti-patterns in LegacyOrderReportService and OrderService to constructor-injected @Repository and pass ArchitectureGuardrailTest"
} | ConvertTo-Json

$plan = Invoke-RestMethod `
    -Uri "http://localhost:8088/api/planner/synthesize" `
    -Method Post `
    -ContentType "application/json" `
    -TimeoutSec 600 `
    -Body $planReq

$plan | ConvertTo-Json -Depth 10
```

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
    -Body $execReq

$result | ConvertTo-Json -Depth 10

cd C:\Users\htota\mcp\spring-di-refactor-slice
mvn test
```

### Test 3: Autonomous OTLP `ERROR` Log Trigger (`POST /v1/logs`)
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
    -Body $otlpLog | ConvertTo-Json -Depth 10
```

### Test 4: MCP Tool Call (`POST /mcp` -> `synthesize_refactor_plan`) & A2A v1.0 (`POST /a2a`)
```powershell
$mcpCall = @{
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

## 8. Troubleshooting

| Symptom | Cause | Fix |
| :--- | :--- | :--- |
| `Repository path not allowed or does not exist: /workspaces/<service>` | Container missing `/workspaces` mount or symlink | Mount `-v "C:/Users/htota/mcp:/workspaces"` and `-v "C:/Users/htota/source/repos:/workspaces/source-repos"` across all 4 agents, or register via `POST /api/v1/registry/services`. |
| `.NET` build fails with `MSB3021` / `MSB3027` file lock on `bin/` or `obj/` | Visual Studio or `dotnet run` holds a lock on Windows NTFS | `build-verifier-service` builds with `--artifacts-path /tmp/dotnet-artifacts/<hash>`; stop the Visual Studio debugger (`Shift+F5`) before Stage 3 writes source files. |
| `Verifier failed: Unrecognized token 'Tool'` | `build-verifier-service` returned a plain-text MCP error string | Handled in `CodeTransformerAgent.verifyViaBifrost` by checking `isError` / non-JSON payloads before `readTree`. |
| `permission denied for table service_repo_registry` | Table created by `metrics_admin` without granting `metrics_writer` | Run `GRANT ALL PRIVILEGES ON TABLE public.service_repo_registry TO metrics_writer;` in `microservice_metrics`. |
| `could not auto resolve a provider` (400 from Bifrost) | Model prefix does not match a configured Bifrost provider | Use `gemini/gemini-3.5-flash-lite` or `ollama/qwen2.5-coder-14b-cpu:latest`. |
| `DEDUPLICATED` response on repeated test runs | SHA-256 fingerprint already recorded in `triage_incidents` | Set `"forceReplan": true` in `/api/triage/plan-and-execute` or delete the service row from `public.triage_incidents`. |
