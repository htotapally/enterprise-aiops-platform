// incident-triage-agent/src/main/java/com/enterprise/aiops/planner/service/A2ATransformerDispatcher.java
package com.enterprise.aiops.planner.service;

import com.enterprise.aiops.contracts.plan.RefactorPlan;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class A2ATransformerDispatcher {

    private static final Logger log = LoggerFactory.getLogger(A2ATransformerDispatcher.class);

    private final RestClient restClient;
    private final String transformerA2aUrl;

    public A2ATransformerDispatcher(
            @Value("${planner.transformer.a2a-url:http://ast-code-transformer-agent:8080/a2a}") String transformerA2aUrl,
            @Value("${planner.transformer.timeout-seconds:1800}") int timeoutSeconds) {
        this.transformerA2aUrl = transformerA2aUrl;
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(Duration.ofSeconds(15));
        rf.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        this.restClient = RestClient.builder()
                .requestFactory(rf)
                .build();
    }

    public Map<String, Object> dispatch(String taskId, RefactorPlan plan) {
        String id = (taskId != null && !taskId.isBlank()) ? taskId : "plan-" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, Object> a2aEnvelope = Map.of(
                "jsonrpc", "2.0",
                "id", id,
                "method", "SendMessage",
                "params", Map.of(
                        "message", Map.of(
                                "messageId", "msg-" + id,
                                "role", "user",
                                "parts", List.of(
                                        Map.of("data", plan)
                                )
                        )
                )
        );

        String traceparent = buildTraceparentHeader();
        log.info("Dispatching A2A SendMessage id={} to {} (traceparent={})", id, transformerA2aUrl, traceparent);

        RestClient.RequestBodySpec spec = restClient.post()
                .uri(transformerA2aUrl)
                .header("A2A-Version", "1.0")
                .contentType(MediaType.APPLICATION_JSON);

        if (traceparent != null) {
            spec = spec.header("traceparent", traceparent);
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> response = spec.body(a2aEnvelope).retrieve().body(Map.class);
        return response != null ? response : Map.of("status", "EMPTY_RESPONSE");
    }

    private String buildTraceparentHeader() {
        SpanContext ctx = Span.current().getSpanContext();
        if (!ctx.isValid()) {
            return null;
        }
        return String.format("00-%s-%s-%s",
                ctx.getTraceId(),
                ctx.getSpanId(),
                ctx.getTraceFlags().asHex());
    }
}
