# ==============================================================================
# Stage 1: Build aiops-contracts + build-verifier-service using Maven & JDK 21
# ==============================================================================
FROM maven:3.9.9-eclipse-temurin-21 AS builder

WORKDIR /build

# Copy parent POM and module POMs first for Docker layer caching
COPY pom.xml ./
COPY aiops-contracts/pom.xml aiops-contracts/pom.xml
COPY build-verifier-service/pom.xml build-verifier-service/pom.xml
COPY incident-triage-agent/pom.xml incident-triage-agent/pom.xml
COPY aiops-governance-coordinator/pom.xml aiops-governance-coordinator/pom.xml

# Pre-fetch dependencies
RUN mvn -B -pl build-verifier-service -am dependency:go-offline

# Copy source code and package the Spring Boot executable JAR
COPY aiops-contracts/src aiops-contracts/src
COPY build-verifier-service/src build-verifier-service/src

RUN mvn -B -pl build-verifier-service -am package -DskipTests


# ==============================================================================
# Stage 2: Runtime image (JDK 21 + Git + Maven; runs as root for NTFS volume R/W)
# ==============================================================================
FROM eclipse-temurin:21-jdk-jammy

RUN apt-get update \
    && apt-get install -y --no-install-recommends git curl ca-certificates maven \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

COPY --from=builder /build/build-verifier-service/target/build-verifier-service-*.jar /app/build-verifier-service.jar

RUN mkdir -p /workspaces /root/.m2

EXPOSE 8082

ENV SERVER_PORT=8082 \
    VERIFIER_PUBLIC_BASE_URL=http://build-verifier-service:8082 \
    VERIFIER_ALLOWED_ROOTS=/workspaces,/tmp \
    OTEL_EXPORTER_OTLP_TRACES_ENDPOINT=http://docker.internal \
    JAVA_TOOL_OPTIONS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0"

HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
  CMD curl -fsS http://localhost:8082/actuator/health || exit 1

ENTRYPOINT ["java", "-jar", "/app/build-verifier-service.jar"]

