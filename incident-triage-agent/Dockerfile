FROM maven:3.9.9-eclipse-temurin-21 AS builder

WORKDIR /build
COPY pom.xml ./
COPY aiops-contracts/pom.xml aiops-contracts/pom.xml
COPY build-verifier-service/pom.xml build-verifier-service/pom.xml
COPY incident-triage-agent/pom.xml incident-triage-agent/pom.xml
COPY aiops-governance-coordinator/pom.xml aiops-governance-coordinator/pom.xml

RUN mvn -B -pl incident-triage-agent -am dependency:go-offline

COPY aiops-contracts/src aiops-contracts/src
COPY incident-triage-agent/src incident-triage-agent/src

RUN mvn -B -pl incident-triage-agent -am package -DskipTests

FROM eclipse-temurin:21-jdk-jammy

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl ca-certificates \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY --from=builder /build/incident-triage-agent/target/incident-triage-agent-*.jar /app/incident-triage-agent.jar

RUN mkdir -p /repos /workspaces

EXPOSE 8088

ENV SERVER_PORT=8088 \
    PLANNER_PUBLIC_BASE_URL=http://incident-triage-agent:8088 \
    PLANNER_ALLOWED_ROOTS=/repos,/workspaces,/tmp \
    BIFROST_BASE_URL=http://docker.internal \
    TRANSFORMER_A2A_URL=http://ast-code-transformer-agent:8080/a2a \
    OTEL_EXPORTER_OTLP_TRACES_ENDPOINT=http://docker.internal \
    JAVA_TOOL_OPTIONS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0"

HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
  CMD curl -fsS http://localhost:8088/actuator/health || exit 1

ENTRYPOINT ["java", "-jar", "/app/incident-triage-agent.jar"]
