# Enterprise AIOps Platform — .NET 10 (`cdotweb`) Onboarding Context

**Updated:** December 11, 2026  
**Workspace Root:** `C:\Users\htota\mcp\enterprise-aiops-platform`  
**Code Transformer Repo:** `C:\Users\htota\mcp\ast-code-transformer-agent`  
**Java Sample Repo:** `C:\Users\htota\mcp\spring-di-refactor-slice`  
**New Target Repo (.NET 10):** `cdotweb` (maps inside containers to `/repos/cdotweb`)

---

## 1. End-to-End Platform Architecture & Ports

```text
[Kafka: prod.app.exceptions (6 partitions, keyed by service_name)]
       │ (aiops-kafka :9092 host / :29092 internal)
       ▼
[aiops-incident-ingress] (Python 3.12 + Pluggable Language Registry: plugins/csharp_plugin.py, java_plugin.py)
       │ (SHA-256 dedupe in metrics-postgres :5433 -> Temporal gRPC :7233)
       ▼
[aiops-temporal (:7233)] ◄──► [aiops-temporal-ui (:8233, Keycloak OIDC SSO)]
       │
       ▼
[aiops-governance-coordinator (:8089)] (Spring Boot 3.4.3 + Temporal Worker + Keycloak JWT/M2M)
  ├── Stage 1: build-verifier-service (:8087 -> :8082/mcp)  [Baseline Gate - NEEDS .NET 10 SUPPORT]
  ├── Stage 2: incident-triage-agent (:8088/a2a)            [RefactorPlan - NEEDS .NET 10 RULES]
  ├── Stage 3: ast-code-transformer-agent (:8086 -> :8080)  [AST Guardrails - NEEDS C# SUPPORT]
  │      └── Calls build-verifier via Bifrost: http://mcp-bifrost-gateway:8080/mcp/buildverifier
  └── Stage 4: GovernancePolicyEngine + RuleDistillationService ──► [mcp-bifrost-gateway (:18080/:8080)] ──► [Langfuse (:3000)]
```

### Credentials & Quick Access
* **Temporal Web UI (`http://localhost:8233`):** `aiops-admin` / `Admin@12345` (or `aiops-operator` / `Operator@12345`)
* **Keycloak Admin (`http://localhost:8180/admin`):** `admin` / `admin_change_me` (Realm: `aiops`)
* **PostgreSQL (`localhost:5433`, DB `microservice_metrics`):** `metrics_admin` / `metrics_pass`

---

## 2. Completed Milestones (Verified Working)

1. **Root-Cause Analysis of Target `.NET 10` Defect (`cdotweb`):**
   * **Bug:** `System.Net.CookieException` in `Program.cs` inside `ConfigureStateAndHttpInfrastructure` (`handler.CookieContainer.Add(...)`).
   * **Cause:** `HttpContext.Request.Cookies` blindly forwards all `localhost` cookies—including a persistent JSON cookie from Langfuse (`:3000`) containing raw commas/quotes (`{"origin":"http://localhost:3000","projectId":"..."}`), violating RFC 6265.
   * **Expected Ground-Truth Fix:** Filter `context.Request.Cookies` for keys starting with `".AspNetCore."` (`StringComparison.OrdinalIgnoreCase`) and wrap `cookie.Value` in `Uri.EscapeDataString(...)`.
2. **Kafka Hardening & Auto-Initialization (`docker-compose.kafka.yml`):**
   * `aiops-kafka` (`apache/kafka:3.9.0`) and `aiops-vector-shipper` set to `restart: unless-stopped` (survives Windows reboots).
   * Added `KAFKA_NUM_PARTITIONS: 6` and one-shot `aiops-kafka-init` container so `prod.app.exceptions` is automatically verified at **6 partitions** on every `docker compose -f docker-compose.kafka.yml up -d`.
   * Kafka CLI path inside `aiops-kafka` is `/opt/kafka/bin/kafka-topics.sh` and `/opt/kafka/bin/kafka-console-producer.sh`.
3. **Milestone 1 Complete — Pluggable Multi-Language `aiops-incident-ingress`:**
   * Refactored `incident-ingress-worker/` into a clean plugin architecture:
     * `incident-ingress-worker/app.py` (zero hardcoded language regexes)
     * `incident-ingress-worker/plugins/base.py` (`LanguagePlugin` ABC)
     * `incident-ingress-worker/plugins/java_plugin.py` (`JavaPlugin`)
     * `incident-ingress-worker/plugins/csharp_plugin.py` (`CSharpPlugin`)
     * `incident-ingress-worker/plugins/__init__.py` (auto-discovers plugins via `pkgutil.iter_modules`)
   * Supports dynamic `"repo_dir"` in incoming Kafka JSON payloads (falling back to `SERVICE_REPO_MAP`).
   * **Verified End-to-End:** Keyed Kafka event (`cdotweb|{...}`) auto-detected `[csharp]`, parsed `target=Program.cs`, recorded SHA-256 fingerprint in `public.triage_incidents`, and dispatched workflow `remediation-kafka-INC-eea816ae` (`traceId: 1935a6a8657c46669e358bf5ebb5d572`) to Temporal.

---

## 3. Incremental Roadmap & Exact Resume Point (Next Session)

### Resume Here: Milestone 2 — Stage 1 (`build-verifier-service` on `:8087`)
1. **Locate `cdotweb` on Windows host & inspect `build-verifier-service`:**
   ```powershell
   docker inspect build-verifier-service --format "{{json .Mounts}} | {{index .Config.Labels \"com.docker.compose.project.config_files\"}}"
   Get-ChildItem C:\Users\htota\mcp -Directory
   Get-ChildItem C:\Users\htota -Directory -Recurse -Depth 2 -Filter "*cdotweb*" -ErrorAction SilentlyContinue
   ```
2. **Mount `/repos/cdotweb`:** Add the host volume mount for `cdotweb` -> `/repos/cdotweb` to `build-verifier-service` and `ast-code-transformer-agent`.
3. **Add `.NET 10` Build Support to `build-verifier-service`:**
   * Install the **.NET 10 SDK** in `build-verifier-service`'s `Dockerfile`.
   * Update its build runner so repositories containing `.csproj` or `.sln` run `dotnet build` instead of Maven/Gradle.
4. **Verify Milestone 2:** Reset/re-run `remediation-kafka-INC-eea816ae` in Temporal (`http://localhost:8233`) and confirm **Stage 1 (Baseline Gate)** passes green on `cdotweb`.

### Remaining Milestones After Milestone 2
* **Milestone 3 (Stage 2 — `incident-triage-agent` `:8088`):** Seed `.NET 10 / ASP.NET Core` rules into `public.planner_rule_catalog` so Triage produces a valid `RefactorPlan` targeting `Program.cs` (`ConfigureStateAndHttpInfrastructure`).
* **Milestone 4 (Stage 3 — `ast-code-transformer-agent` `:8086`):** Add C# syntax/AST validation (Roslyn or Tree-sitter C#) and verify the generated `.AspNetCore.` cookie filter + `Uri.EscapeDataString` patch passes `dotnet build` via Bifrost (`http://mcp-bifrost-gateway:8080/mcp/buildverifier`).
* **Milestone 5 (Live Telemetry):** Add `Confluent.Kafka` / Serilog exception sink inside `cdotweb` producing keyed events (`Key = "cdotweb"`) to `localhost:9092` on `prod.app.exceptions`.

---

## 4. Post-Windows-Reboot Quick Recovery Commands

If Microsoft restarts the machine again before the next session, run from `C:\Users\htota\mcp\enterprise-aiops-platform`:

```powershell
# 1. Check all containers (all core services now have restart: unless-stopped)
docker ps -a --format "table {{.Names}}\t{{.Status}}\t{{.Ports}}"

# 2. If Kafka or Ingress needs manual start/check:
docker compose -f docker-compose.kafka.yml up -d
docker logs --tail 10 aiops-incident-ingress
```
