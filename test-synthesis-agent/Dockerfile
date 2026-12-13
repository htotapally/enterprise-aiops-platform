# Stage 1: Build multi-module dependencies + test-synthesis-agent
FROM maven:3.9.9-eclipse-temurin-21-alpine AS builder
WORKDIR /build

# Copy root POM and module POMs first for Docker layer caching
COPY pom.xml .
COPY aiops-contracts/pom.xml aiops-contracts/
COPY aiops-test-support/pom.xml aiops-test-support/
COPY build-verifier-service/pom.xml build-verifier-service/
COPY incident-triage-agent/pom.xml incident-triage-agent/
COPY aiops-governance-coordinator/pom.xml aiops-governance-coordinator/
COPY test-synthesis-agent/pom.xml test-synthesis-agent/

# Copy source trees needed for test-synthesis-agent
COPY aiops-contracts/src aiops-contracts/src
COPY aiops-test-support/src aiops-test-support/src
COPY test-synthesis-agent/src test-synthesis-agent/src

RUN mvn clean package -pl test-synthesis-agent -am -DskipTests

# Stage 2: Lightweight Java 21 Runtime Image
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

RUN addgroup -S aiops && adduser -S aiops -G aiops
COPY --from=builder /build/test-synthesis-agent/target/test-synthesis-agent-0.1.0-SNAPSHOT.jar app.jar

USER aiops
EXPOSE 8094

HEALTHCHECK --interval=15s --timeout=5s --start-period=20s --retries=3 \
  CMD wget -qO- http://localhost:8094/actuator/health | grep -q '"status":"UP"' || exit 1

ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
