package com.enterprise.aiops.testsynth.service;

import com.enterprise.aiops.testsynth.config.TestSynthesisProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Repository
public class BlueprintCatalogRepository {

    private static final Logger log = LoggerFactory.getLogger(BlueprintCatalogRepository.class);

    public record RuleSeed(String code, String stackTag, int priority, String text) {}
    public record RuleGroup(String groupName, List<RuleSeed> rules) {}

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedParameterJdbcTemplate;
    private final ObjectMapper objectMapper;
    private final ResourcePatternResolver resourcePatternResolver;
    private final TestSynthesisProperties properties;

    @Autowired
    public BlueprintCatalogRepository(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            ResourcePatternResolver resourcePatternResolver,
            TestSynthesisProperties properties) {
        this(jdbcTemplate, new NamedParameterJdbcTemplate(jdbcTemplate), objectMapper, resourcePatternResolver, properties);
    }

    BlueprintCatalogRepository(
            JdbcTemplate jdbcTemplate,
            NamedParameterJdbcTemplate namedParameterJdbcTemplate,
            ObjectMapper objectMapper,
            ResourcePatternResolver resourcePatternResolver,
            TestSynthesisProperties properties) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedParameterJdbcTemplate = namedParameterJdbcTemplate;
        this.objectMapper = objectMapper;
        this.resourcePatternResolver = resourcePatternResolver;
        this.properties = properties;
    }

    @PostConstruct
    public void initCatalog() {
        createCatalogSchema();
        List<RuleGroup> groups = loadRuleGroupsFromJson(properties.rules().seedLocationPattern());
        groups.forEach(this::seedRuleGroup);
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
                    log.info("Loaded {} synthesis seed rules from group '{}' ({})",
                            group.rules().size(), group.groupName(), resource.getFilename());
                }
            }
            return groups;
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to load test synthesis rule files from: " + locationPattern, ex);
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

    public String renderActiveRulesBlock(String profile) {
        List<String> tags = properties.rules().resolveTagsForProfile(profile);
        if (tags.isEmpty()) {
            return "";
        }

        List<String> normalizedTags = tags.stream()
                .filter(tag -> tag != null && !tag.isBlank())
                .map(tag -> tag.trim().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();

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
        return String.join("\n", lines);
    }

    public Map<String, String> loadBlueprintsForStack(String stackFolder) {
        String normalizedFolder = Optional.ofNullable(stackFolder)
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse("java-spring");

        String pattern = "classpath*:blueprints/" + normalizedFolder + "/*.txt";
        try {
            Resource[] resources = resourcePatternResolver.getResources(pattern);
            Arrays.sort(resources, Comparator.comparing(r -> Optional.ofNullable(r.getFilename()).orElse("")));

            Map<String, String> templates = new LinkedHashMap<>();
            for (Resource resource : resources) {
                String filename = Optional.ofNullable(resource.getFilename()).orElse("unknown.txt");
                String content = resource.getContentAsString(StandardCharsets.UTF_8);
                templates.put(filename, content);
            }
            return templates;
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to load blueprint templates from: " + pattern, ex);
        }
    }

    public String renderBlueprintPromptSection(String stackFolder) {
        Map<String, String> templates = loadBlueprintsForStack(stackFolder);
        if (templates.isEmpty()) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        templates.forEach((filename, content) -> sb
                .append("### Reference Blueprint: ").append(filename).append("\n")
                .append("```java\n")
                .append(content.strip())
                .append("\n```\n\n"));
        return sb.toString().strip();
    }
}
