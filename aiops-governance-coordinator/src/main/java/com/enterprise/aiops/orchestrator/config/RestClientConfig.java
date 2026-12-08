// aiops-governance-orchestrator/src/main/java/com/enterprise/aiops/orchestrator/config/RestClientConfig.java
package com.enterprise.aiops.orchestrator.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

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
}
