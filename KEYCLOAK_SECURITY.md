# Enterprise AIOps Platform — Keycloak OAuth 2.0 / OIDC Security Guide

This document describes the centralized Identity and Access Management (IAM) security layer implemented across the **Enterprise AIOps Platform** using **Keycloak 26.1.0**, **Temporal OIDC SSO**, and **Spring Security OAuth 2.0 Resource Server / Client**.

---

## 1. Security Architecture Overview

```text
+-------------------------------------------------------------------------+

|                       Keycloak IdP (:8180 / :8080)                      |
|  Realm: aiops  |  Issuer: http://localhost:8180/realms/aiops            |
|  Roles: aiops-admin, aiops-operator, aiops-viewer                       |
+------------------------------------+------------------------------------+
                                     |
         +---------------------------+---------------------------+

         | (1) Authorization Code SSO                            | (2) RS256 JWKS Validation &
         v                                                       |     Client Credentials M2M
+----------------------------------------+      +----------------v------------------------+

|       Temporal Web UI (:8233)          |      |  aiops-governance-coordinator (:8089)   |
|  Client: aiops-console (Confidential)  |      |  - Spring OAuth2 Resource Server        |
|  Callback: /auth/sso/callback          |      |  - Maps realm_access.roles -> ROLE_*    |
+----------------------------------------+      |  - Outbound RestClient M2M Interceptor  |
                                                +----------------+------------------------+
                                                                 | (3) Authorization: Bearer <JWT>
                                                                 v
                                                +-----------------------------------------+

                                                | Downstream Agents (:8088, :8086, :8087) |
                                                | Triage / AST Transformer / Verifier     |
                                                +-----------------------------------------+
```

---

## 2. Keycloak Identity Provider (`aiops-keycloak`)

* **Compose File:** `docker-compose.keycloak.yml`
* **Realm Import File:** `keycloak/aiops-realm.json` (`--import-realm`)
* **Endpoints:**
  * **Host / Browser URL:** `http://localhost:8180` (Admin Console: `http://localhost:8180/admin`, bootstrap credentials: `admin` / `admin_change_me`)
  * **Internal Docker Network URL:** `http://aiops-keycloak:8080` (attached to `aiops-governance-orchestrator_default` and `mcp_default`)
  * **Hostname Pinning:** `--hostname=http://localhost:8180` ensures OIDC discovery endpoints (`issuer`, `authorization_endpoint`, `jwks_uri`) remain consistent across browser redirects and internal container calls.

### Realm Roles (`aiops`)

| Role | Access Level |
| :--- | :--- |
| `aiops-admin` | Full administrative access (`GET`, `POST`, `DELETE` on `/api/**`, workflow resets, policy overrides). |
| `aiops-operator` | Operational execution (`GET`, `POST` on `/api/**` and `/a2a/**`). |
| `aiops-viewer` | Read-only inspection (`GET` on `/api/**` and `/a2a/**`). |

### Pre-Configured Users

| Username | Password | Assigned Realm Roles |
| :--- | :--- | :--- |
| `aiops-admin` | `Admin@12345` | `aiops-admin`, `aiops-operator`, `aiops-viewer` |
| `aiops-operator` | `Operator@12345` | `aiops-operator`, `aiops-viewer` |

### Registered OIDC Clients

| Client ID | Type | Grant Flow | Purpose |
| :--- | :--- | :--- | :--- |
| `aiops-console` | Confidential (`console-secret-change-me`) | Authorization Code / Password | Browser SSO for Temporal Web UI (`:8233`) and web consoles. |
| `aiops-governance-coordinator` | Confidential (`coordinator-secret-change-me`) | `client_credentials` (M2M) | Control plane service account (`aiops-admin` role). |
| `aiops-incident-ingress` | Confidential (`ingress-secret-change-me`) | `client_credentials` (M2M) | Kafka incident consumer service account (`aiops-operator` role). |
| `incident-triage-agent` | Confidential (`triage-secret-change-me`) | `client_credentials` (M2M) | Stage 2 planner service account (`aiops-operator` role). |
| `ast-code-transformer-agent` | Confidential (`transformer-secret-change-me`) | `client_credentials` (M2M) | Stage 3 AST transformer service account (`aiops-operator` role). |
| `build-verifier-service` | Confidential (`verifier-secret-change-me`) | `client_credentials` (M2M) | Stage 1/4 Maven/ArchUnit gatekeeper (`aiops-operator` role). |

---

## 3. Temporal Web UI OIDC SSO (`aiops-temporal-ui`)

* **Compose File:** `docker-compose.temporal.yml`
* **Architecture:**
  * `aiops-temporal` (`temporalio/temporal:latest`): Runs Temporal gRPC server (`:7233`) with `user: "0:0"` for SQLite persistence (`/data/temporal.db`) and moves the built-in unauthenticated UI off `:8233` (`--ui-port=8081`).
  * `aiops-temporal-ui` (`temporalio/ui:latest`): Exposes `:8233` protected by Keycloak OIDC (`TEMPORAL_AUTH_ENABLED=true`, `TEMPORAL_AUTH_TYPE=oidc`).
* **Docker DNS Loopback Bridge:** Uses `extra_hosts: ["localhost:host-gateway"]` so `TEMPORAL_AUTH_PROVIDER_URL=http://localhost:8180/realms/aiops` resolves cleanly both in the user's browser and inside the `aiops-temporal-ui` container during OAuth2 token exchange.

---

## 4. Governance Coordinator Resource Server & M2M Propagation (`aiops-governance-coordinator`)

* **Dependencies Added (`pom.xml`):**
  * `spring-boot-starter-oauth2-resource-server`
  * `spring-boot-starter-oauth2-client`
* **Security Configuration (`SecurityConfig.java`):**
  * **Stateless JWT Validation:** Validates RS256 bearer tokens against Keycloak's internal JWKS URI (`http://aiops-keycloak:8080/realms/aiops/protocol/openid-connect/certs`).
  * **Keycloak Role Extraction:** `JwtAuthenticationConverter` extracts `realm_access.roles` from the JWT and maps each role to `ROLE_<role_name>`.
  * **Endpoint Authorization Rules:**
    * `GET /actuator/health`, `GET /actuator/info` → `permitAll()`
    * `GET /api/**`, `GET /a2a/**` → `hasAnyRole("aiops-viewer", "aiops-operator", "aiops-admin")`
    * `POST /api/**`, `POST /a2a/**` → `hasAnyRole("aiops-operator", "aiops-admin")`
    * `DELETE /api/**` → `hasRole("aiops-admin")`
  * **Outbound M2M Token Propagation:** A `RestClientCustomizer` bean (`keycloakM2mRestClientCustomizer`) uses `OAuth2AuthorizedClientManager` (`client_credentials` grant for `aiops-governance-coordinator`) to automatically attach `Authorization: Bearer <token>` to all outbound A2A/MCP requests sent via `instrumentedRestClient`.

---

## 5. Verification Commands

### Mint an M2M Access Token & Query Protected Coordinator Endpoint
```powershell
# 1. Confirm unauthenticated request is rejected (401 Unauthorized)
try {
    Invoke-RestMethod -Uri "http://localhost:8089/api/governance/policies" -Method Get
} catch {
    Write-Host "Unauthenticated status:" $_.Exception.Response.StatusCode.value__
}

# 2. Mint M2M JWT from Keycloak
$jwt = (Invoke-RestMethod -Uri "http://localhost:8180/realms/aiops/protocol/openid-connect/token" `
  -Method Post -ContentType "application/x-www-form-urlencoded" `
  -Body @{
    grant_type    = "client_credentials"
    client_id     = "aiops-governance-coordinator"
    client_secret = "coordinator-secret-change-me"
  }).access_token

# 3. Call protected endpoint with Bearer JWT (200 OK)
Invoke-RestMethod -Uri "http://localhost:8089/api/governance/policies" `
  -Headers @{ Authorization = "Bearer \$jwt" }
```

---

## 6. Planned Next Security Milestones

1. **Downstream Agent JWT Enforcement:** Enable Spring Security OAuth2 Resource Server on `incident-triage-agent` (`:8088`), `ast-code-transformer-agent` (`:8086`), and `build-verifier-service` (`:8087`) to validate the M2M bearer tokens already propagated by `aiops-governance-coordinator`.
2. **Bifrost & MCP Gateway Security (`:18080`):** Enforce Keycloak JWT / Virtual Key authentication and scope-based tool governance on `mcp-bifrost-gateway`.
3. **Temporal gRPC Authorization (`claimMapper`):** Enforce Keycloak JWT verification on Temporal gRPC (`:7233`) calls from `aiops-incident-ingress` and `aiops-governance-coordinator`.
4. **Production Secret Hardening:** Rotate default realm secrets (`*-secret-change-me`) and move credentials into Docker secrets or HashiCorp Vault.
