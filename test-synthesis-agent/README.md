Test Synthesis Agent (test-synthesis-agent)

Agent #5 in the Enterprise Zero-Trust AIOps Platform.
test-synthesis-agent is a Spring Boot 3.4 / Java 21 microservice that combines deterministic JavaParser AST analysis with LLM synthesis (routed via Bifrost AI Gateway) to generate 4-tier, zero-mock JUnit 5 test suites (ContractBase, PureMock, Stub, and Testcontainers Integration) and validate them through build-verifier-service.

1. Architecture & Synthesis Pipeline

1. Repository & Registry Resolution: Resolves target repository paths via aiops-governance-coordinator (service_repo_registry) or an explicit repoRootOverride container path.
2. Deterministic AST Inspection (TargetClassAnalyzer): Parses the target source file with JavaParser to extract package metadata, annotations (@Service, @RestController, @Repository), constructors, testable methods, and infrastructure dependencies (JDBC_DATABASE, HTTP_REST_CLIENT, KAFKA_MESSAGING).
3. Rule & Few-Shot Blueprint Retrieval: Loads stack-specific synthesis rules (TEST-01–TEST-08) from PostgreSQL (microservice_metrics) and few-shot reference templates from src/main/resources/blueprints/java-spring/.
4. LLM Code Generation (TestSynthesisOrchestrator): Sends the structured AST metadata, rules, and blueprints to mcp-bifrost-gateway (/v1/chat/completions) to synthesize four isolated test artifacts:
	• CONTRACT_BASE: Abstract<Class>ContractTest.java (pure JUnit 5 behavioral contract with createSut() and seedState() hooks; zero Mockito).
	• PURE_MOCK: <Class>PureMockTest.java (@RunOnTestTier(TestTier.PURE_MOCK)).
	• STUB: <Class>StubTest.java (@RunOnTestTier(TestTier.STUB), using H2 in-memory or lightweight stubs when database dependencies exist).
	• INTEGRATION: <Class>IntegrationTest.java (@RunOnTestTier(TestTier.INTEGRATION), using @SpringBootTest and Testcontainers).
5. Dual Protocol Exposure & Closed-Loop Verification:
	• REST API (POST /api/v1/tests/synthesize): Secured via Keycloak OAuth2/JWT (aiops-operator or aiops-admin realm roles).
	• MCP Server (POST /mcp): Exposes the synthesize_tests tool via Streamable HTTP JSON-RPC 2.0 for Bifrost MCP routing (/mcp/testsynthesizer).
	• Automated Build Verification: When dryRun: false and runVerification: true, writes generated files to disk and invokes build-verifier-service (/mcp) to verify Maven compilation, JUnit 5 execution, and ArchUnit compliance.

2. Prerequisites & Shared Infrastructure

Ensure the platform's shared Docker networks and core services are running before starting test-synthesis-agent:
• Java 21 & Maven 3.9+ (for local builds and test runs)
• Docker & Docker Compose
• External Docker Networks:
	• enterprise-aiops-platform_default
	• aiops-governance-orchestrator_default
	• mcp_default
• Upstream Dependencies:

Service	Container Name	Host Port	Internal URL	Purpose
Keycloak IdP
	aiops-keycloak	8180	http://aiops-keycloak:8080	OAuth2/JWT authentication & RBAC
PostgreSQL
	metrics-postgres	5433	jdbc:postgresql://host.docker.internal:5433/microservice_metrics	Synthesis rules & blueprint catalog
Bifrost Gateway
	mcp-bifrost-gateway	18080	http://mcp-bifrost-gateway:8080	LLM routing & MCP tool proxy
Governance Coordinator
	aiops-governance-coordinator	8089	http://aiops-governance-coordinator:8089	Dynamic repository & service registry
Build Verifier
	build-verifier-service	8087	http://build-verifier-service:8082/mcp	Automated Maven/ArchUnit verification
Langfuse (Optional)
	langfuse-langfuse-web-1	3000	http://host.docker.internal:3000/api/public/otel/v1/traces	OpenTelemetry trace export


3. Configuration (Environment Variables)

All runtime settings in test-synthesis-agent/docker-compose.yml:

Variable	Default / Example	Description
SERVER_PORT
	8094	HTTP port exposed by Spring Boot
POSTGRES_URL
	jdbc:postgresql://host.docker.internal:5433/microservice_metrics	PostgreSQL JDBC URL
POSTGRES_USER / POSTGRES_PASSWORD
	metrics_writer / writer_pass	Database credentials
KEYCLOAK_JWKS_URI
	http://aiops-keycloak:8080/realms/aiops/protocol/openid-connect/certs	JWKS endpoint for RS256 token validation
BIFROST_BASE_URL
	http://mcp-bifrost-gateway:8080	Bifrost OpenAI-compatible base URL
BIFROST_VIRTUAL_KEY
	""	Optional x-bf-vk header (leave empty when using provider-prefixed model IDs)
SYNTHESIS_MODEL
	gemini/gemini-3.5-flash or ollama/qwen2.5-coder-7b-cpu:latest	Provider-prefixed model ID registered in Bifrost
SYNTHESIS_ALLOWED_ROOTS
	/repos,/workspaces,/tmp	Allowed container root directories for file reads/writes
OTEL_EXPORTER_OTLP_TRACES_ENDPOINT
	http://host.docker.internal:3000/api/public/otel/v1/traces	OTLP HTTP trace receiver

Local Ollama Tip (CPU Execution): If running local Ollama models on CPU (OLLAMA_NUM_GPU=0), use a 7B coder model (ollama/qwen2.5-coder-7b-cpu:latest) or increase default_request_timeout_in_seconds under Bifrost UI → Providers → ollama → Network Config to 600+ seconds and set OLLAMA_MAX_LOADED_MODELS=2 on your host so background workers do not evict your model mid-generation.

4. Building & Running with Docker


Build Maven Artifact Locally (Optional)

From the repository root (C:\Users\htota\mcp\enterprise-aiops-platform):
powershell
mvn clean install -DskipTests -pl test-synthesis-agent -am
Use code with caution.

Build & Start the Container

The Dockerfile uses a multi-stage Maven + Eclipse Temurin 21 JRE build. From test-synthesis-agent/:
powershell
# Build image and start in detached mode
docker compose up -d --build

# Verify container health
docker ps --filter "name=test-synthesis-agent"
curl http://localhost:8094/actuator/health
Use code with caution.

View Application Logs

powershell
# Follow application logs (filtering out background OTel exporter noise)
docker logs -f test-synthesis-agent 2>&1 | Select-String -NotMatch "HttpExporter|okhttp3"
Use code with caution.

5. Invoking Test Synthesis


Option A: Authenticated REST API (POST /api/v1/tests/synthesize)

Requires a Keycloak M2M bearer token with the aiops-operator or aiops-admin role:
powershell
# 1. Mint Keycloak M2M access token
$token = (Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8180/realms/aiops/protocol/openid-connect/token" `
  -ContentType "application/x-www-form-urlencoded" `
  -Body @{
      grant_type    = "client_credentials"
      client_id     = "aiops-governance-coordinator"
      client_secret = "coordinator-secret-change-me"
  }).access_token

# 2. Run dry-run synthesis against a target class
$body = @{
    serviceName      = "enterprise-aiops-platform"
    repoRootOverride = "/workspaces/enterprise-aiops-platform"
    targetClassPath  = "test-synthesis-agent/src/main/java/com/enterprise/aiops/testsynth/service/TargetClassAnalyzer.java"
    profile          = "java-test-synthesis"
    dryRun           = $true
    runVerification  = $false
} | ConvertTo-Json

$res = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8094/api/v1/tests/synthesize" `
  -Headers @{ Authorization = "Bearer $token" } `
  -ContentType "application/json" `
  -TimeoutSec 600 `
  -Body $body

$res | Select-Object status, targetClass, detectedInfrastructure
$res.generatedFiles | Select-Object tier, relativePath
Use code with caution.

Option B: MCP Tool Call via Bifrost (POST /mcp/testsynthesizer)

test-synthesis-agent exposes /mcp and is registered in Bifrost (:18080) under the server name testsynthesizer (tool name: testsynthesizer-synthesize_tests):
powershell
# List available MCP tools
Invoke-RestMethod -Method Post `
  -Uri "http://localhost:18080/mcp/testsynthesizer" `
  -ContentType "application/json" `
  -Body '{"jsonrpc":"2.0","id":1,"method":"tools/list"}' | ConvertTo-Json -Depth 6

# Invoke synthesize_tests through Bifrost MCP proxy
$mcpCall = @{
    jsonrpc = "2.0"
    id      = 2
    method  = "tools/call"
    params  = @{
        name      = "testsynthesizer-synthesize_tests"
        arguments = @{
            serviceName      = "enterprise-aiops-platform"
            repoRootOverride = "/workspaces/enterprise-aiops-platform"
            targetClassPath  = "test-synthesis-agent/src/main/java/com/enterprise/aiops/testsynth/service/TargetClassAnalyzer.java"
            profile          = "java-test-synthesis"
            dryRun           = $true
            runVerification  = $false
        }
    }
} | ConvertTo-Json -Depth 6

$mcpRes = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:18080/mcp/testsynthesizer" `
  -ContentType "application/json" `
  -TimeoutSec 600 `
  -Body $mcpCall

$parsed = $mcpRes.result.content[0].text | ConvertFrom-Json
$parsed.generatedFiles | Select-Object tier, relativePath
Use code with caution.

6. Running Unit, Contract, Stub & Integration Tests

Tests are organized into four execution tiers controlled by the -Daiops.test.tiers system property:

Tier Flag (-Daiops.test.tiers=...)	What Runs	Infrastructure Required
pure-mock (default)
	Fast isolated unit tests (TestTier.PURE_MOCK)	None
stub
	In-memory H2 / stubbed dependency tests (TestTier.STUB)	None
integration
	Full Spring context & Testcontainers tests (TestTier.INTEGRATION)	Running Docker daemon
all
	Executes all 4 tiers (PURE_MOCK, STUB, INTEGRATION, and ArchUnit rules)	Running Docker daemon


Run Commands (from Repository Root)

powershell
# Run default fast unit tests
mvn test -pl test-synthesis-agent

# Run stub tier tests
Use code with caution.