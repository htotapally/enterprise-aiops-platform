package com.enterprise.aiops.planner.service;

import com.enterprise.aiops.planner.config.PlannerRuleProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class AbstractPlanningRuleRepositoryContractTest {

    protected PlanningRuleRepository sut;

    protected abstract PlanningRuleRepository createSut();

    protected abstract void seedRuleEntry(
            String ruleCode,
            String stackTag,
            int priority,
            String ruleText,
            boolean enabled
    );

    protected PlannerRuleProperties defaultTestProperties() {
        return new PlannerRuleProperties(
                "classpath*:rules/*.json",
                "java-spring",
                Map.of(
                        "java-spring", List.of("java-spring", "archunit", "jdbc", "java-records", "logging", "gates", "collaborators", "clean-code"),
                        "dotnet-aspnet", List.of("dotnet-aspnet", "clean-code"),
                        "java-test-synthesis", List.of("java-spring", "archunit", "logging", "clean-code", "java-test-synthesis"),
                        "dotnet-test-synthesis", List.of("dotnet-aspnet", "clean-code", "dotnet-test-synthesis")
                )
        );
    }

    @BeforeEach
    void setUpSut() {
        this.sut = createSut();
    }

    @Test
    @DisplayName("Should resolve default Java remediation tags when stackTag is null or blank")
    void shouldDefaultToJavaRemediationRulesWhenStackIsBlank() {
        seedRuleEntry("PLAN-01", "java-spring", 10, "Java Spring target rule", true);
        seedRuleEntry("PLAN-08", "clean-code", 80, "Use lookup maps over if/else", true);
        seedRuleEntry("DOTNET-01", "dotnet-aspnet", 10, "Dotnet specific rule", true);

        String rendered = sut.renderActiveRulesBlockForStack("   ");

        assertThat(rendered)
                .contains("1. [PLAN-01] Java Spring target rule")
                .contains("2. [PLAN-08] Use lookup maps over if/else")
                .doesNotContain("DOTNET-01");
    }

    @Test
    @DisplayName("Should isolate dotnet-aspnet profile rules from Java rules")
    void shouldIsolateDotnetProfileRules() {
        seedRuleEntry("DOTNET-01", "dotnet-aspnet", 10, "Preserve Program.cs routes", true);
        seedRuleEntry("PLAN-08", "clean-code", 80, "Use lookup maps over if/else", true);
        seedRuleEntry("PLAN-01", "java-spring", 10, "Java Spring rule", true);

        String rendered = sut.renderActiveRulesBlockForStack("DOTNET-ASPNET");

        assertThat(rendered)
                .contains("1. [DOTNET-01] Preserve Program.cs routes")
                .contains("2. [PLAN-08] Use lookup maps over if/else")
                .doesNotContain("PLAN-01");
    }

    @Test
    @DisplayName("Should load java-test-synthesis profile including shared clean-code rules")
    void shouldLoadJavaTestSynthesisProfile() {
        seedRuleEntry("TEST-01", "java-test-synthesis", 100, "Generate 4-tier test hierarchy", true);
        seedRuleEntry("PLAN-08", "clean-code", 80, "Use lookup maps over if/else", true);
        seedRuleEntry("PLAN-03", "jdbc", 30, "JDBC DriverManager rule", true);

        String rendered = sut.renderActiveRulesBlockForStack("java-test-synthesis");

        assertThat(rendered)
                .contains("1. [PLAN-08] Use lookup maps over if/else")
                .contains("2. [TEST-01] Generate 4-tier test hierarchy")
                .doesNotContain("PLAN-03");
    }

    @Test
    @DisplayName("Should pass through custom stackTag when not mapped in stackTagProfiles")
    void shouldPassThroughUnmappedCustomStackTag() {
        seedRuleEntry("CUSTOM-01", "python-fastapi", 15, "Use Pydantic v2 models", true);
        seedRuleEntry("PLAN-01", "java-spring", 10, "Java Spring rule", true);

        String rendered = sut.renderActiveRulesBlockForStack("python-fastapi");

        assertThat(rendered)
                .isEqualTo("1. [CUSTOM-01] Use Pydantic v2 models");
    }

    @Test
    @DisplayName("Should exclude disabled rules and return empty string for empty tag list")
    void shouldExcludeDisabledRulesAndHandleEmptyTags() {
        seedRuleEntry("PLAN-99", "java-spring", 5, "Disabled experimental rule", false);
        seedRuleEntry("PLAN-01", "java-spring", 10, "Active rule", true);

        String rendered = sut.renderActiveRulesBlockForTags(List.of("java-spring"));
        String emptyRendered = sut.renderActiveRulesBlockForTags(List.of());

        assertThat(rendered)
                .contains("[PLAN-01] Active rule")
                .doesNotContain("PLAN-99");
        assertThat(emptyRendered).isEmpty();
    }

    @Test
    @DisplayName("Should upsert new rule and increment observation_count on conflict")
    void shouldUpsertRuleAndTrackObservations() {
        sut.upsertRule("DISTILL-01", "java-spring", 55, "Initial distilled rule", "DISTILLED", true);
        sut.upsertRule("DISTILL-01", "java-spring", 50, "Refined distilled rule", "DISTILLED", true);

        List<Map<String, Object>> allRules = sut.listAllRules();

        assertThat(allRules)
                .filteredOn(row -> "DISTILL-01".equals(row.get("rule_code")))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.get("rule_text")).isEqualTo("Refined distilled rule");
                    assertThat(((Number) row.get("priority")).intValue()).isEqualTo(50);
                    assertThat(((Number) row.get("observation_count")).intValue()).isEqualTo(2);
                });
    }
}
