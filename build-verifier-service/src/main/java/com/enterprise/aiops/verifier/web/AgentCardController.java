package com.enterprise.aiops.verifier.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
public class AgentCardController {

    private final String publicBaseUrl;

    public AgentCardController(
            @Value("${verifier.public-base-url:http://build-verifier-service:8082}") String publicBaseUrl) {
        this.publicBaseUrl = publicBaseUrl;
    }

    @GetMapping({"/.well-known/agent.json", "/.well-known/agent-card.json"})
    public Map<String, Object> agentCard() {
        String a2aEndpoint = publicBaseUrl + "/a2a";

        return Map.of(
            "name", "build-verifier-service",
            "description", "Deterministic Maven compiler, JUnit test, and ArchUnit governance verification worker.",
            "version", "0.1.0",
            "supportedInterfaces", List.of(
                Map.of(
                    "url", a2aEndpoint,
                    "protocolBinding", "JSONRPC",
                    "protocolVersion", "1.0"
                )
            ),
            "defaultInputModes", List.of("application/json", "text/plain"),
            "defaultOutputModes", List.of("application/json", "text/plain"),
            "capabilities", Map.of(
                "streaming", false,
                "pushNotifications", false,
                "extendedAgentCard", false
            ),
            "skills", List.of(
                Map.of(
                    "id", "verify_maven_build",
                    "name", "Verify Maven Build & ArchUnit Rules",
                    "description", "Runs mvn compile, test, ArchUnit-only, or verify in a workspace and returns structured compiler/test diagnostics.",
                    "tags", List.of("maven", "java", "archunit", "build", "verification"),
                    "inputModes", List.of("application/json"),
                    "outputModes", List.of("application/json")
                )
            )
        );
    }
}
