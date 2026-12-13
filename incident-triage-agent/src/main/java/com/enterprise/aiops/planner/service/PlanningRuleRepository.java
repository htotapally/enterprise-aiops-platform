package com.enterprise.aiops.planner.service;

import com.enterprise.aiops.planner.config.PlannerRuleProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Repository
public class PlanningRuleRepository {

    private static final Logger log = LoggerFactory.getLogger(PlanningRuleRepository.class);

    public record RuleSeed(String code, String stackTag, int priority, String text) {}
    public record RuleGroup(String groupName, List<RuleSeed> rules) {}

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedParameterJdbcTemplate;
    private final ObjectMapper objectMapper;
    private final ResourcePatternResolver resourcePatternResolver;
    private final PlannerRuleProperties ruleProperties;

    @org.springframework.beans.factory.annotation.Autowired
    public PlanningRuleRepository(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            ResourcePatternResolver resourcePatternResolver,
            PlannerRuleProperties ruleProperties) {
        this(jdbcTemplate, new NamedParameterJdbcTemplate(jdbcTemplate), objectMapper, resourcePatternResolver, ruleProperties);
    }

    PlanningRuleRepository(
            JdbcTemplate jdbcTemplate,
            NamedParameterJdbcTemplate namedParameterJdbcTemplate,
            ObjectMapper objectMapper,
            ResourcePatternResolver resourcePatternResolver,
            PlannerRuleProperties ruleProperties) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedParameterJdbcTemplate = namedParameterJdbcTemplate;
        this.objectMapper = objectMapper;
        this.resourcePatternResolver = resourcePatternResolver;
        this.ruleProperties = ruleProperties;
    }    

    @PostConstruct
    public void initSchemaAndSeedRules() {
        createCatalogSchema();
        List<RuleGroup> seedGroups = loadRuleGroupsFromJson(ruleProperties.seedLocationPattern());
        seedGroups.forEach(this::seedRuleGroup);
    }

    private void createCatalogSchema() {
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS planner_rule_catalog (
                rule_code VARCHAR(64) PRIMARY KEY,
                stack_tag VARCHAR(64) NOT NULL DEFAULT 'java-spring',
                priority INT NOT NULL DEFAULT 100,
                rule_text TEXT NOT NULL,
                source VARCHAR(32) NOT NULL DEFAULT 'SEED',
                observation_count INT NOT NULL DEFAULT 1,
                enabled BOOLEAN NOT NULL DEFAULT TRUE,
                updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW()
            )
            """);
    }

    List<RuleGroup> loadRuleGroupsFromJson(String locationPattern) {
        try {
            Resource[] resources = resourcePatternResolver.getResources(locationPattern);
            Arrays.sort(resources, Comparator.comparing(r -> Optional.ofNullable(r.getFilename()).orElse("")));

            List<RuleGroup> groups = new ArrayList<>();
            for (Resource resource : resources) {
                try (InputStream is = resource.getInputStream()) {
                    RuleGroup group = objectMapper.readValue(is, RuleGroup.class);
                    groups.add(group);
                    log.info("Loaded {} planner seed rules from group '{}' ({})",
                            group.rules().size(), group.groupName(), resource.getFilename());
                }
            }
            return groups;
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to load planner rule seed files from: " + locationPattern, ex);
        }
    }

    private void seedRuleGroup(RuleGroup group) {
        String sql = """
            MERGE INTO planner_rule_catalog AS target
            USING (VALUES (?, ?, ?, ?, 'SEED', 1, TRUE)) AS src (rule_code, stack_tag, priority, rule_text, source, observation_count, enabled)
               ON target.rule_code = src.rule_code
             WHEN NOT MATCHED THEN
                  INSERT (rule_code, stack_tag, priority, rule_text, source, observation_count, enabled)
                  VALUES (src.rule_code, src.stack_tag, src.priority, src.rule_text, src.source, src.observation_count, src.enabled)
            """;

        jdbcTemplate.batchUpdate(sql, group.rules(), group.rules().size(), (ps, rule) -> {
            ps.setString(1, rule.code());
            ps.setString(2, rule.stackTag());
            ps.setInt(3, rule.priority());
            ps.setString(4, rule.text());
        });
    }

    public String renderActiveRulesBlock() {
        return renderActiveRulesBlockForTags(ruleProperties.defaultTags());
    }

    public String renderActiveRulesBlockForStack(String stackTag) {
        return renderActiveRulesBlockForTags(ruleProperties.resolveTagsForStack(stackTag));
    }

    public String renderActiveRulesBlockForTags(List<String> stackTags) {
        if (stackTags == null || stackTags.isEmpty()) {
            return "";
        }
        List<String> normalizedTags = stackTags.stream()
                .filter(tag -> tag != null && !tag.isBlank())
                .map(tag -> tag.trim().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();

        if (normalizedTags.isEmpty()) {
            return "";
        }

        String sql = """
            SELECT rule_code, rule_text
              FROM planner_rule_catalog
             WHERE enabled = TRUE
               AND LOWER(stack_tag) IN (:stackTags)
             ORDER BY priority ASC, observation_count DESC, rule_code ASC
            """;

        MapSqlParameterSource params = new MapSqlParameterSource("stackTags", normalizedTags);
        List<Map<String, Object>> rows = namedParameterJdbcTemplate.queryForList(sql, params);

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
            MERGE INTO planner_rule_catalog AS target
            USING (VALUES (?, ?, ?, ?, ?, 1, ?, NOW())) AS src (rule_code, stack_tag, priority, rule_text, source, observation_count, enabled, updated_at)
               ON target.rule_code = src.rule_code
             WHEN MATCHED THEN
                  UPDATE SET
                      stack_tag = src.stack_tag,
                      priority = src.priority,
                      rule_text = src.rule_text,
                      source = src.source,
                      observation_count = target.observation_count + 1,
                      enabled = src.enabled,
                      updated_at = NOW()
             WHEN NOT MATCHED THEN
                  INSERT (rule_code, stack_tag, priority, rule_text, source, observation_count, enabled, updated_at)
                  VALUES (src.rule_code, src.stack_tag, src.priority, src.rule_text, src.source, src.observation_count, src.enabled, src.updated_at)
            """, ruleCode, stackTag, priority, ruleText, source, enabled);
    }

}
