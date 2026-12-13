package com.enterprise.aiops.planner.service;

import com.enterprise.aiops.planner.config.PlannerRuleProperties;
import com.enterprise.aiops.testing.RunOnTestTier;
import com.enterprise.aiops.testing.TestTier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

@RunOnTestTier(TestTier.INTEGRATION)
@SpringBootTest
@Testcontainers
class PlanningRuleRepositoryIntegrationTest extends AbstractPlanningRuleRepositoryContractTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableConfigurationProperties(PlannerRuleProperties.class)
    @Import(PlanningRuleRepository.class)
    static class TestSliceConfig {
    }

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private PlanningRuleRepository springManagedRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    protected PlanningRuleRepository createSut() {
        jdbcTemplate.execute("TRUNCATE TABLE planner_rule_catalog");
        return springManagedRepository;
    }

    @Override
    protected void seedRuleEntry(String ruleCode, String stackTag, int priority, String ruleText, boolean enabled) {
        jdbcTemplate.update("""
            INSERT INTO planner_rule_catalog (rule_code, stack_tag, priority, rule_text, source, observation_count, enabled)
            VALUES (?, ?, ?, ?, 'SEED', 1, ?)
            """, ruleCode, stackTag, priority, ruleText, enabled);
    }

    @Test
    @DisplayName("Integration: Should idempotently seed real Postgres catalog without duplicating rows")
    void shouldIdempotentlySeedRealPostgresCatalog() {
        sut.initSchemaAndSeedRules();
        int firstCount = sut.listAllRules().size();

        // Second invocation must hit MERGE INTO ... WHEN NOT MATCHED THEN INSERT
        sut.initSchemaAndSeedRules();
        int secondCount = sut.listAllRules().size();

        assertThat(firstCount).isGreaterThanOrEqualTo(15);
        assertThat(secondCount).isEqualTo(firstCount);
    }
}
