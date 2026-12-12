package com.enterprise.aiops.planner.service;

import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Repository
public class PlanningRuleRepository {

    private final JdbcTemplate jdbcTemplate;

    public PlanningRuleRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    public void initSchemaAndSeedRules() {
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS planner_rule_catalog (
                rule_code VARCHAR(64) PRIMARY KEY,
                stack_tag VARCHAR(64) NOT NULL DEFAULT 'java-spring',
                priority INT NOT NULL DEFAULT 100,
                rule_text TEXT NOT NULL,
                source VARCHAR(32) NOT NULL DEFAULT 'SEED',
                observation_count INT NOT NULL DEFAULT 1,
                enabled BOOLEAN NOT NULL DEFAULT TRUE,
                updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
            )
            """);

        seedRule("PLAN-01", "java-spring", 10,
                "Every file that must be CREATED (e.g., new @Repository classes, new JUnit 5 test classes) or MODIFIED MUST be explicitly listed in `steps[].targets` and have a detailed entry in `steps[].instructions`.");
        seedRule("PLAN-02", "archunit", 20,
                "Package placement MUST follow ArchUnit layer conventions: `@Repository` classes MUST be placed in `<basePackage>.repository` (`src/main/java/<basePackagePath>/repository/<Name>Repository.java`), NEVER in `..legacy..`. `@Service` classes stay in their existing package (`..legacy..` or `..service..`). Test classes MUST mirror the package of the class under test under `src/test/java/<basePackagePath>/...`.");
        seedRule("PLAN-03", "jdbc", 30,
                "Inspect `pom.xml` and existing `@Value` properties BEFORE choosing JDBC APIs: if no `DataSource` / `spring-boot-starter-jdbc` bean is configured, forbid `JdbcTemplate` and `DataSource` and use constructor-injected `@Value(\"${app.db.url}\") String dbUrl, @Value(\"${app.db.user}\") String dbUser, @Value(\"${app.db.password}\") String dbPassword` with `DriverManager.getConnection(dbUrl, dbUser, dbPassword)` inside the `@Repository` class.");
        seedRule("PLAN-04", "java-records", 40,
                "Do NOT overwrite existing domain records/DTOs (such as `OrderSummary`) unless required; reference their exact top-level package and ALWAYS include the exact canonical constructor signature and parameter types (e.g., `com.example.demo.model.OrderSummary(long id, String region, double amount)`) in that file's `instructions`.");
        seedRule("PLAN-05", "logging", 50,
                "Every class that logs MUST declare its own `private static final Logger log = LoggerFactory.getLogger(<ClassName>.class);` (never reference another class's `logger` field, `System.out`, or `printStackTrace()`).");
        seedRule("PLAN-06", "gates", 60,
                "Step 1 MUST contain all production `src/main/java/...` files with `\"gate\": \"compile\"`. Step 2 MUST contain the JUnit 5 + Mockito test file(s) under `src/test/java/...` with `\"gate\": \"test\"`.");
        seedRule("PLAN-07", "collaborators", 70,
                "Whenever File A calls a newly extracted method on File B, explicitly specify the EXACT public method name, parameter list, and return type (e.g., `public List<OrderSummary> findOrdersByRegion(String region)`) in BOTH files' `instructions` so callers and callees match 100%.");
    }

    private void seedRule(String code, String stackTag, int priority, String text) {
        jdbcTemplate.update("""
            INSERT INTO planner_rule_catalog (rule_code, stack_tag, priority, rule_text, source, observation_count, enabled)
            VALUES (?, ?, ?, ?, 'SEED', 1, TRUE)
            ON CONFLICT (rule_code) DO NOTHING
            """, code, stackTag, priority, text);
    }

    public String renderActiveRulesBlock() {
        return renderActiveRulesBlockForStack("java-spring");
    }

    public String renderActiveRulesBlockForStack(String stackTag) {
        boolean isDotnet = "dotnet-aspnet".equalsIgnoreCase(stackTag);
        String sql = isDotnet
            ? """
              SELECT rule_code, rule_text
                FROM planner_rule_catalog
               WHERE enabled = TRUE AND stack_tag = 'dotnet-aspnet'
               ORDER BY priority ASC, observation_count DESC, rule_code ASC
              """
            : """
              SELECT rule_code, rule_text
                FROM planner_rule_catalog
               WHERE enabled = TRUE AND stack_tag <> 'dotnet-aspnet'
               ORDER BY priority ASC, observation_count DESC, rule_code ASC
              """;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        List<String> lines = new ArrayList<>();
        int idx = 1;
        for (Map<String, Object> row : rows) {
            lines.add(idx++ + ". [" + row.get("rule_code") + "] " + row.get("rule_text"));
        }
        return String.join("\n            ", lines);
    }

    public List<Map<String, Object>> listAllRules() {
        return jdbcTemplate.queryForList("""
            SELECT rule_code, stack_tag, priority, rule_text, source, observation_count, enabled, updated_at
              FROM planner_rule_catalog
             ORDER BY priority ASC, rule_code ASC
            """);
    }

    public void upsertRule(String ruleCode, String stackTag, int priority, String ruleText, String source, boolean enabled) {
        jdbcTemplate.update("""
            INSERT INTO planner_rule_catalog (rule_code, stack_tag, priority, rule_text, source, observation_count, enabled, updated_at)
            VALUES (?, ?, ?, ?, ?, 1, ?, NOW())
            ON CONFLICT (rule_code) DO UPDATE SET
                stack_tag = EXCLUDED.stack_tag,
                priority = EXCLUDED.priority,
                rule_text = EXCLUDED.rule_text,
                source = EXCLUDED.source,
                observation_count = planner_rule_catalog.observation_count + 1,
                enabled = EXCLUDED.enabled,
                updated_at = NOW()
            """, ruleCode, stackTag, priority, ruleText, source, enabled);
    }
}