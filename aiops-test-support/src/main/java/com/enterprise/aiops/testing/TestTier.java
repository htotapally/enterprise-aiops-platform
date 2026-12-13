package com.enterprise.aiops.testing;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

public enum TestTier {
    PURE_MOCK("pure-mock"),
    STUB("stub"),
    INTEGRATION("integration");

    public static final String SYSTEM_PROPERTY = "aiops.test.tiers";
    public static final String ENV_VARIABLE = "AIOPS_TEST_TIERS";

    private final String key;

    TestTier(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    public static Set<TestTier> resolveActiveTiers() {
        String raw = System.getProperty(SYSTEM_PROPERTY);
        if (raw == null || raw.isBlank()) {
            raw = System.getenv(ENV_VARIABLE);
        }
        // Default for CI/CD pipelines: execute fast PURE_MOCK tests only
        if (raw == null || raw.isBlank()) {
            return EnumSet.of(PURE_MOCK);
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if ("all".equals(normalized)) {
            return EnumSet.allOf(TestTier.class);
        }
        Set<TestTier> parsed = Arrays.stream(normalized.split(","))
                .map(String::trim)
                .filter(token -> !token.isEmpty())
                .map(TestTier::fromKey)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(TestTier.class)));

        return parsed.isEmpty() ? EnumSet.of(PURE_MOCK) : parsed;
    }

    public static TestTier fromKey(String token) {
        String normalized = token.trim().toLowerCase(Locale.ROOT);
        return Arrays.stream(values())
                .filter(tier -> tier.key.equals(normalized) || tier.name().equalsIgnoreCase(normalized))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown TestTier '" + token + "'. Valid values: pure-mock, stub, integration, all"));
    }
}
