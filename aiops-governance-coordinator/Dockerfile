FROM maven:3.9.9-eclipse-temurin-21 AS builder

WORKDIR /build
COPY pom.xml ./
COPY aiops-contracts/pom.xml aiops-contracts/pom.xml
COPY build-verifier-service/pom.xml build-verifier-service/pom.xml
COPY incident-triage-agent/pom.xml incident-triage-agent/pom.xml
COPY aiops-governance-coordinator/pom.xml aiops-governance-coordinator/pom.xml

RUN mvn -B -pl aiops-governance-coordinator -am dependency:go-offline

COPY aiops-contracts/src aiops-contracts/src
COPY aiops-governance-coordinator/src aiops-governance-coordinator/src

RUN mvn -B -pl aiops-governance-coordinator -am package -DskipTests

FROM eclipse-temurin:21-jdk-jammy

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl ca-certificates \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY --from=builder /build/aiops-governance-coordinator/target/aiops-governance-coordinator-*.jar /app/aiops-governance-coordinator.jar
COPY aiops-governance-coordinator/config /app/config

EXPOSE 8089

ENV SERVER_PORT=8089 \
    COORDINATOR_PUBLIC_BASE_URL=http://aiops-governance-coordinator:8089 \
    OTEL_SERVICE_NAME=aiops-governance-coordinator \
    OTEL_EXPORTER_OTLP_TRACES_ENDPOINT=http://docker.internal \
    JAVA_TOOL_OPTIONS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0"

HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
  CMD curl -fsS http://localhost:8089/actuator/health || exit 1

ENTRYPOINT ["java", "-jar", "/app/aiops-governance-coordinator.jar"]
