package com.enterprise.aiops.planner.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

@ConfigurationProperties(prefix = "planner.transformer.rules")
public record PlannerRuleProperties(
        String seedLocationPattern,
        String defaultProfile,
        Map<String, List<String>> stackTagProfiles
) {
    public PlannerRuleProperties {
        seedLocationPattern = (seedLocationPattern == null || seedLocationPattern.isBlank())
                ? "classpath*:rules/*.json"
                : seedLocationPattern.trim();

        defaultProfile = (defaultProfile == null || defaultProfile.isBlank())
                ? "java-spring"
                : defaultProfile.trim().toLowerCase(Locale.ROOT);

        stackTagProfiles = (stackTagProfiles == null)
                ? Map.of()
                : stackTagProfiles.entrySet().stream()
                        .collect(Collectors.toUnmodifiableMap(
                                entry -> entry.getKey().trim().toLowerCase(Locale.ROOT),
                                entry -> entry.getValue() == null ? List.of() : List.copyOf(entry.getValue())
                        ));
    }

    public List<String> defaultTags() {
        return stackTagProfiles.getOrDefault(defaultProfile, List.of(defaultProfile));
    }

    public List<String> resolveTagsForStack(String stackTag) {
        if (stackTag == null || stackTag.isBlank()) {
            return defaultTags();
        }
        String normalized = stackTag.trim().toLowerCase(Locale.ROOT);
        return stackTagProfiles.getOrDefault(normalized, List.of(normalized));
    }
}
