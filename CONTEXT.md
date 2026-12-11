# Enterprise AIOps Platform — Session Continuation Context

**Updated:** December 10, 2026  
**Workspace Root:** `C:\Users\htota\mcp\enterprise-aiops-platform`  
**Code Transformer Repo:** `C:\Users\htota\mcp\ast-code-transformer-agent`  
**Target Sample Repo:** `C:\Users\htota\mcp\spring-di-refactor-slice`

---

## 1. End-to-End Platform Architecture

```text
[spring-di-refactor-slice/logs/app.json.log]
       │ (Vector tailing, read_from = "end")
       ▼
[aiops-vector-shipper] ──► [aiops-kafka (:9092 / :29092, topic: prod.app.exceptions)]
                                  │
                                  ▼
                       [aiops-incident-ingress] (Python worker, SHA-256 dedupe in metrics-postgres)
                                  │ (temporalio gRPC -> aiops-remediation-queue)
                                  ▼
                 [aiops-temporal (:7233)] ◄──► [aiops-temporal-ui (:8233, Keycloak OIDC SSO)]
                                  │
                                  ▼
           [aiops-governance-coordinator (:8089)] (Spring Boot 3.4.3 + Temporal Worker + Keycloak JWT/M2M)
             ├── Stage 1: build-verifier-service (:8087 -> :8082/mcp)  [Baseline Gate - Keycloak JWT Protected]
             ├── Stage 2: incident-triage-agent (:8088/a2a)            [RefactorPlan - Keycloak JWT Protected]
             ├── Stage 3: ast-code-transformer-agent (:8086 -> :8080)  [AST Guardrails - Keycloak JWT + M2M Relay]
             │      └── Calls build-verifier via Bifrost proxy: http://mcp-bifrost-gateway:8080/mcp/buildverifier
             └── Stage 4: GovernancePolicyEngine + RuleDistillationService ──► [mcp-bifrost-gateway (:18080/:8080)] ──► [Langfuse (:3000)]
```

---

## 2. Active Containers, Ports & Networks

| Container Name | Image / Stack | Host Port | Internal Container Port | Shared Docker Networks |
| :--- | :--- | :--- | :--- | :--- |
| `aiops-keycloak` | `quay.io/keycloak/keycloak:26.1.0` | `8180` | `http://aiops-keycloak:8080` | `aiops-governance-orchestrator_default`, `mcp_default` |
| `aiops-temporal` | `temporalio/temporal:latest` (`user: "0:0"`) | `7233` | `aiops-temporal:7233` | `aiops-governance-orchestrator_default` |
| `aiops-temporal-ui` | `temporalio/ui:latest` (`extra_hosts: localhost:host-gateway`) | `8233` | `8080` (OIDC SSO protected) | `aiops-governance-orchestrator_default` |
| `aiops-governance-coordinator` | `enterprise-aiops/aiops-governance-coordinator:latest` | `8089` | `8089` (JWT + M2M outbound) | `aiops-governance-orchestrator_default`, `ast-code-transformer-agent_default`, `mcp_default` |
| `incident-triage-agent` | `enterprise-aiops/incident-triage-agent:latest` | `8088` | `8088` (JWT protected) | `aiops-governance-orchestrator_default`, `ast-code-transformer-agent_default`, `mcp_default` |
| `build-verifier-service` | `enterprise-aiops/build-verifier-service:0.1.0` | `8087` | `8082` (JWT protected) | `aiops-governance-orchestrator_default`, `mcp_default` |
| `ast-code-transformer-agent` | `ast-code-transformer-agent-code-transformer-agent` | `8086` | `8080` (JWT + M2M `/mcp/*` relay) | `ast-code-transformer-agent_default`, `aiops-governance-orchestrator_default`, `mcp_default` |
| `aiops-incident-ingress` | Python `confluent-kafka` + `temporalio` + `psycopg` | — | Kafka -> Temporal gRPC | `aiops-governance-orchestrator_default`, `aiops-kafka_default` |
| `mcp-bifrost-gateway` | Bifrost LLM & MCP Gateway | `18080` | `8080` (`http://mcp-bifrost-gateway:8080`) | `mcp_default`, `aiops-governance-orchestrator_default` |
| `metrics-postgres` | PostgreSQL (`microservice_metrics`) | `5433` | `host.docker.internal:5433` | Host port mapped |

*(Note: Host port `8080` is occupied by `mcp-demo`. Inside Docker, `mcp-bifrost-gateway` listens on `:8080` and `aiops-keycloak` listens on `:8080`.)*

---

## 3. Completed Milestones (Ready to Use)

1. **Keycloak IdP (`:8180`):**
   * `docker-compose.keycloak.yml` + `keycloak/aiops-realm.json` (`--import-realm`, `--hostname=http://localhost:8180`).
   * Admin Console: `http://localhost:8180/admin` (`admin` / `admin_change_me`).
   * Realm `aiops`: roles `aiops-admin`, `aiops-operator`, `aiops-viewer`; users `aiops-admin` (`Admin@12345`) and `aiops-operator` (`Operator@12345`); confidential M2M clients (`aiops-console`, `aiops-governance-coordinator`, `aiops-incident-ingress`, `incident-triage-agent`, `ast-code-transformer-agent`, `build-verifier-service`).
2. **Temporal Web UI OIDC SSO (`:8233`):**
   * `docker-compose.temporal.yml` runs `aiops-temporal` (`:7233`, `user: "0:0"`) + `aiops-temporal-ui` (`:8233`) authenticated via Keycloak `aiops-console` (`console-secret-change-me`).
3. **Zero-Trust JWT Enforcement Across All 4 Spring Boot Services:**
   * **`aiops-governance-coordinator` (`:8089`):** `SecurityConfig.java` validates RS256 JWTs (`http://aiops-keycloak:8080/realms/aiops/protocol/openid-connect/certs`), maps `realm_access.roles` -> `ROLE_*`, and attaches M2M `Authorization: Bearer` tokens on outbound `RestClient` calls.
   * **`incident-triage-agent` (`:8088`), `build-verifier-service` (`:8087`), `ast-code-transformer-agent` (`:8086`):** All 3 have `AgentSecurityConfig.java` enforcing `ROLE_aiops-operator` / `ROLE_aiops-admin` on `/a2a/**`, `/mcp/**`, `/api/**` (verified `401 Unauthorized` without token).
   * **`ast-code-transformer-agent` M2M `/mcp/*` Relay:** `AgentSecurityConfig.java` attaches its `keycloak-m2m` bearer token on requests matching `/mcp/*` (used when `CodeTransformerAgent` calls `http://mcp-bifrost-gateway:8080/mcp/buildverifier`).
4. **Rule Catalog (`public.planner_rule_catalog`):**
   * Conflicting `PLAN-09` disabled (`enabled = false`); `PLAN-DTO-01` (`priority = 10`) active enforcing `com.example.demo.legacy.LegacyOrderReportService.OrderSummary` consistency.

---

## 4. Exact Resume Point for Next Session

1. **Verify `remediation-kafka-INC-ac51f968` End-to-End Across Secured Agents:**
   * Confirm `ast-code-transformer-agent` finished `docker compose up -d --build` with the `/mcp/*` M2M token relay.
   * Check whether `mcp-bifrost-gateway` forwards the incoming `Authorization` header to `/mcp/buildverifier` (if Bifrost strips `Authorization` by default, add `forward_headers: ["Authorization"]` in Bifrost's `buildverifier` MCP config).
   * Reset workflow `remediation-kafka-INC-ac51f968` in Temporal (`http://localhost:8233`) to verify Stage 1 → 2 → 3 → 4 completes cleanly.
2. **Secure `mcp-bifrost-gateway` (`:18080` / `:8080`):**
   * Run `docker inspect mcp-bifrost-gateway` to check its image, config mounts, and env vars, then enforce Keycloak JWT / Virtual Key governance on Bifrost.
3. **Enforce Temporal Server gRPC JWT Authorization (`claimMapper`):**
   * Enable JWT authorization on `aiops-temporal` (`:7233`) and attach Keycloak M2M tokens in `aiops-incident-ingress` (Python) and `aiops-governance-coordinator` (Java).
4. **Final Polish & Git Commits:**
   * Sync `public.triage_incidents.status` on Stage 4 completion in `RemediationActivitiesImpl.java` and commit/push all repositories.

---

## 5. Critical Container Run Reminders

* **`aiops-governance-coordinator`:** Must always mount `-v "C:/Users/htota/mcp/enterprise-aiops-platform/aiops-governance-coordinator/config:/app/config:ro"` so `file:config/agent-registry.json` resolves at startup.
* **`incident-triage-agent`:** Must use `BIFROST_BASE_URL="http://mcp-bifrost-gateway:8080"` (internal container port `8080`, not host port `18080`).
