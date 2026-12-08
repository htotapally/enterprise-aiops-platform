# `build-verifier-service`

Deterministic Maven compiler, JUnit test, and ArchUnit governance verification worker for the **Enterprise AIOps Platform**. Exposes both **A2A v1.0 JSON-RPC (`/a2a`)** and **Model Context Protocol (`/mcp`)** endpoints with W3C OpenTelemetry trace propagation and portable Docker DNS resolution.

---

## Prerequisites

- **Docker Desktop** running (Linux containers mode)
- Existing Docker networks: `mcp_default` and `aiops-governance-orchestrator_default`
- Local repositories mounted under `C:\Users\htota\mcp` (mapped to `/workspaces` inside the container)
- **Bifrost AI Gateway** (`mcp-bifrost-gateway`) running on `mcp_default` (host port `18080`, internal port `8080`)

---

## 1. Build the Docker Image

Run from the **monorepo root (`enterprise-aiops-platform/`)** so Maven builds both `aiops-contracts` and `build-verifier-service`:

```powershell
docker build -t enterprise-aiops/build-verifier-service:0.1.0 -f build-verifier-service/Dockerfile .
```

---

## 2. Remove Existing Container & Image (Clean Rebuild)

```powershell
# Stop and remove the running container
docker rm -f build-verifier-service

# Optional: Remove the existing image if doing a clean rebuild
docker rmi enterprise-aiops/build-verifier-service:0.1.0
```

---

## 3. Run the Docker Container (Portable Docker DNS)

Starts `build-verifier-service` on `mcp_default`, connects it to `aiops-governance-orchestrator_default`, maps host port **`8087`** to container port **`8082`**, mounts `/workspaces`, and persists Maven dependencies in `aiops-m2-cache`:

```powershell
docker run -d `
  --name build-verifier-service `
  --network mcp_default `
  -p 8087:8082 `
  -e VERIFIER_PUBLIC_BASE_URL=http://build-verifier-service:8082 `
  -e MANAGEMENT_TRACING_ENABLED=false `
  -e OTEL_SDK_DISABLED=true `
  -v C:\Users\htota\mcp:/workspaces `
  -v aiops-m2-cache:/home/aiops/.m2 `
  enterprise-aiops/build-verifier-service:0.1.0

# Attach to governance network so orchestrator agents can resolve build-verifier-service:8082
docker network connect aiops-governance-orchestrator_default build-verifier-service
```

*(Note: When connecting to your OpenTelemetry Collector + Langfuse, remove `-e MANAGEMENT_TRACING_ENABLED=false` and `-e OTEL_SDK_DISABLED=true` and pass `-e OTEL_EXPORTER_OTLP_TRACES_ENDPOINT=http://docker.internal`.)*

---

## 4. Check Container Status, Networks & Logs

```powershell
# Check container health, ports, and attached networks
docker ps --filter "name=build-verifier-service" --format "table {{.Names}}\t{{.Status}}\t{{.Ports}}\t{{.Networks}}"

# View startup and execution logs
docker logs build-verifier-service

# Stream live logs in real time
docker logs -f build-verifier-service
```

---

## 5. Verification & Smoke Tests

### A. Direct Service Health & A2A v1.0 Agent Card
```powershell
# Spring Boot Actuator health check
curl.exe -i http://localhost:8087/actuator/health

# A2A v1.0 Agent Card manifest
curl.exe -i http://localhost:8087/.well-known/agent.json
```

### B. Direct A2A JSON-RPC Call (`POST http://localhost:8087/a2a`)
Runs a Maven goal (`COMPILE`, `TEST`, `ARCHUNIT_ONLY`, or `VERIFY`) inside `/workspaces`:

```powershell
$a2aBody = @'
{
  "jsonrpc": "2.0",
  "id": "smoke-a2a-1",
  "method": "tasks/send",
  "params": {
    "message": {
      "role": "user",
      "parts": [{
        "kind": "data",
        "data": {
          "workspacePath": "/workspaces/enterprise-aiops-platform",
          "goal": "COMPILE"
        }
      }]
    }
  }
}
'@

Invoke-RestMethod -Uri "http://localhost:8087/a2a" `
  -Method Post `
  -ContentType "application/json" `
  -Body \$a2aBody | ConvertTo-Json -Depth 10
```

### C. Governed MCP Call via Bifrost Gateway (`POST http://localhost:18080/mcp/buildverifier`)
Tests the registered `verify_maven_build` tool through Bifrost:

```powershell
\$mcpBody = @'
{
  "jsonrpc": "2.0",
  "id": "bifrost-mcp-test-1",
  "method": "tools/call",
  "params": {
    "name": "verify_maven_build",
    "arguments": {
      "workspacePath": "/workspaces/enterprise-aiops-platform",
      "goal": "COMPILE"
    }
  }
}
'@

Invoke-RestMethod -Uri "http://localhost:18080/mcp/buildverifier" `
  -Method Post `
  -Headers @{ Accept = "application/json, text/event-stream" } `
  -ContentType "application/json" `
  -Body \$mcpBody | ConvertTo-Json -Depth 10
```

---

## 6. Bifrost AI Gateway Registration Reference

### MCP Server Registration (`buildverifier`)
- **Name:** `buildverifier`
- **Connection Type:** `HTTP (Streamable)`
- **Connection URL:** `http://build-verifier-service:8082/mcp` *(or `http://docker.internal`)*
- **Allowed Extra Headers:** `traceparent, tracestate, x-langfuse-trace-id`
- **Tools:** `verify_maven_build` (`Enabled: ON`, `Auto-execute: ON`)
- **Ping Available for Health Check:** `OFF`

### A2A v1.0 Agent Registration (`build-verifier-service`)
- **Agent Card URL:** `http://build-verifier-service:8082/.well-known/agent.json`
- **Protocol Binding:** `JSONRPC` (`protocolVersion: "1.0"`)
- **Upstream Endpoint:** `http://build-verifier-service:8082/a2a`
