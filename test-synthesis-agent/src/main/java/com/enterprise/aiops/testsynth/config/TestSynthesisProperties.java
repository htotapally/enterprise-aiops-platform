package com.enterprise.aiops.testsynth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@ConfigurationProperties(prefix = "test-synthesis")
public record TestSynthesisProperties(
        List<String> allowedRoots,
        BifrostConfig bifrost,
        DownstreamConfig downstream,
        RuleConfig rules
) {
    public TestSynthesisProperties {
        allowedRoots = (allowedRoots == null || allowedRoots.isEmpty())
                ? List.of("/repos", "/workspaces", "/tmp")
                : List.copyOf(allowedRoots);

        bifrost = Optional.ofNullable(bifrost)
                .orElseGet(() -> new BifrostConfig("http://docker.internal", "", "nimo/qwen2.5-coder-14b-cpu:latest", 600));

        downstream = Optional.ofNullable(downstream)
                .orElseGet(() -> new DownstreamConfig(
                        "http://aiops-governance-coordinator:8089",
                        "http://ast-code-transformer-agent:8086/a2a",
                        "http://build-verifier-service:8087/mcp"));

        rules = Optional.ofNullable(rules)
                .orElseGet(() -> new RuleConfig(
                        "classpath*:rules/*.json",
                        "classpath*:blueprints/**/*.txt",
                        "java-test-synthesis",
                        Map.of()));
    }

    public record BifrostConfig(
            String baseUrl,
            String virtualKey,
            String model,
            int timeoutSeconds
    ) {
        public BifrostConfig {
            baseUrl = Optional.ofNullable(baseUrl).filter(s -> !s.isBlank()).orElse("http://docker.internal");
            virtualKey = Optional.ofNullable(virtualKey).orElse("");
            model = Optional.ofNullable(model).filter(s -> !s.isBlank()).orElse("nimo/qwen2.5-coder-14b-cpu:latest");
            timeoutSeconds = timeoutSeconds > 0 ? timeoutSeconds : 600;
        }
    }

    public record DownstreamConfig(
            String registryBaseUrl,
            String transformerA2aUrl,
            String verifierMcpUrl
    ) {
        public DownstreamConfig {
            registryBaseUrl = Optional.ofNullable(registryBaseUrl).filter(s -> !s.isBlank()).orElse("http://aiops-governance-coordinator:8089");
            transformerA2aUrl = Optional.ofNullable(transformerA2aUrl).filter(s -> !s.isBlank()).orElse("http://ast-code-transformer-agent:8086/a2a");
            verifierMcpUrl = Optional.ofNullable(verifierMcpUrl).filter(s -> !s.isBlank()).orElse("http://build-verifier-service:8087/mcp");
        }
    }

    public record RuleConfig(
            String seedLocationPattern,
            String blueprintLocationPattern,
            String defaultProfile,
            Map<String, List<String>> stackTagProfiles
    ) {
        public RuleConfig {
            seedLocationPattern = Optional.ofNullable(seedLocationPattern).filter(s -> !s.isBlank()).orElse("classpath*:rules/*.json");
            blueprintLocationPattern = Optional.ofNullable(blueprintLocationPattern).filter(s -> !s.isBlank()).orElse("classpath*:blueprints/**/*.txt");
            defaultProfile = Optional.ofNullable(defaultProfile).filter(s -> !s.isBlank()).map(s -> s.trim().toLowerCase(Locale.ROOT)).orElse("java-test-synthesis");
            stackTagProfiles = (stackTagProfiles == null)
                    ? Map.of()
                    : stackTagProfiles.entrySet().stream()
                            .collect(Collectors.toUnmodifiableMap(
                                    e -> e.getKey().trim().toLowerCase(Locale.ROOT),
                                    e -> e.getValue() == null ? List.of() : List.copyOf(e.getValue())
                            ));
        }

        public List<String> resolveTagsForProfile(String profile) {
            String key = Optional.ofNullable(profile)
                    .map(p -> p.trim().toLowerCase(Locale.ROOT))
                    .filter(p -> !p.isEmpty())
                    .orElse(defaultProfile);
            return stackTagProfiles.getOrDefault(key, List.of(key));
        }
    }
}
