package com.enterprise.aiops.planner.service;

import com.enterprise.aiops.testing.RunOnTestTier;
import com.enterprise.aiops.testing.TestTier;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@RunOnTestTier(TestTier.STUB)
class PlanningRuleRepositoryStubTest extends AbstractPlanningRuleRepositoryContractTest {

    private JdbcTemplate h2JdbcTemplate;

    @Override
    protected PlanningRuleRepository createSut() {
        String dbUrl = "jdbc:h2:mem:stub_" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(dbUrl, "sa", "");
        this.h2JdbcTemplate = new JdbcTemplate(dataSource);

        PlanningRuleRepository repository = new PlanningRuleRepository(
                h2JdbcTemplate,
                new ObjectMapper(),
                new PathMatchingResourcePatternResolver(),
                defaultTestProperties()
        );

        repository.initSchemaAndSeedRules();
        h2JdbcTemplate.execute("DELETE FROM planner_rule_catalog");
        return repository;
    }

    @Override
    protected void seedRuleEntry(String ruleCode, String stackTag, int priority, String ruleText, boolean enabled) {
        h2JdbcTemplate.update("""
            INSERT INTO planner_rule_catalog (rule_code, stack_tag, priority, rule_text, source, observation_count, enabled)
            VALUES (?, ?, ?, ?, 'SEED', 1, ?)
            """, ruleCode, stackTag, priority, ruleText, enabled);
    }

    @Test
    @DisplayName("Stub: Should load and seed all classpath JSON rule files via initSchemaAndSeedRules")
    void shouldSeedAllClasspathJsonRuleGroups() {
        h2JdbcTemplate.execute("DELETE FROM planner_rule_catalog");

        sut.initSchemaAndSeedRules();

        assertThat(sut.listAllRules())
                .extracting(row -> (String) row.get("rule_code"))
                .contains("PLAN-01", "PLAN-08", "TEST-01", "DOTNET-TEST-01");
    }
}
