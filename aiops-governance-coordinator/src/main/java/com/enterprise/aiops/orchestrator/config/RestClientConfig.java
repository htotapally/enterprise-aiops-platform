package com.enterprise.aiops.orchestrator.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;

@Configuration
public class RestClientConfig {

    /**
     * Injecting Spring Boot's auto-configured RestClient.Builder ensures OpenTelemetry
     * automatically injects W3C traceparent headers on all outbound A2A & MCP calls.
     */
    @Bean
    public RestClient instrumentedRestClient(
            RestClient.Builder builder,
            @Value("${orchestrator.agents.timeout-seconds:1800}") int timeoutSeconds) {
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(Duration.ofSeconds(15));
        rf.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        return builder.requestFactory(rf).build();
    }

    @Bean
    public AgentRegistry agentRegistry(
            ObjectMapper objectMapper,
            @Value("${orchestrator.agent-registry-path:file:config/agent-registry.json}") Resource registryResource
    ) throws IOException {
        try (InputStream is = registryResource.getInputStream()) {
            return objectMapper.readValue(is, AgentRegistry.class);
        }
    }
}
