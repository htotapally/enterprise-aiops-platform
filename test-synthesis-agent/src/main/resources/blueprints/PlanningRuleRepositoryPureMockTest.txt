package com.enterprise.aiops.planner.service;

import com.enterprise.aiops.testing.RunOnTestTier;
import com.enterprise.aiops.testing.TestTier;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@RunOnTestTier(TestTier.PURE_MOCK)
@ExtendWith(MockitoExtension.class)
class PlanningRuleRepositoryPureMockTest extends AbstractPlanningRuleRepositoryContractTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private NamedParameterJdbcTemplate namedParameterJdbcTemplate;

    @Mock
    private ResourcePatternResolver resourcePatternResolver;

    private final List<Map<String, Object>> mockStore = new ArrayList<>();

    @Override
    @SuppressWarnings("unchecked")
    protected PlanningRuleRepository createSut() {
        mockStore.clear();

        lenient().when(namedParameterJdbcTemplate.queryForList(anyString(), any(MapSqlParameterSource.class)))
                .thenAnswer(invocation -> {
                    MapSqlParameterSource params = invocation.getArgument(1);
                    List<String> capturedTags = (List<String>) params.getValue("stackTags");

                    return mockStore.stream()
                            .filter(r -> Boolean.TRUE.equals(r.get("enabled")))
                            .filter(r -> capturedTags != null && capturedTags.contains(((String) r.get("stack_tag")).toLowerCase(Locale.ROOT)))
                            .sorted(Comparator
                                    .comparingInt((Map<String, Object> r) -> (Integer) r.get("priority"))
                                    .thenComparing(r -> (String) r.get("rule_code")))
                            .toList();
                });

        lenient().when(jdbcTemplate.update(
                        anyString(), anyString(), anyString(), any(Integer.class),
                        anyString(), anyString(), any(Boolean.class)))
                .thenAnswer(invocation -> {
                    String code = invocation.getArgument(1);
                    String tag = invocation.getArgument(2);
                    int priority = invocation.getArgument(3);
                    String text = invocation.getArgument(4);
                    String source = invocation.getArgument(5);
                    boolean enabled = invocation.getArgument(6);

                    mockStore.stream()
                            .filter(r -> code.equals(r.get("rule_code")))
                            .findFirst()
                            .ifPresentOrElse(existing -> {
                                existing.put("stack_tag", tag);
                                existing.put("priority", priority);
                                existing.put("rule_text", text);
                                existing.put("source", source);
                                existing.put("enabled", enabled);
                                existing.put("observation_count", ((Integer) existing.get("observation_count")) + 1);
                            }, () -> seedRuleEntry(code, tag, priority, text, enabled));
                    return 1;
                });

        lenient().when(jdbcTemplate.queryForList(anyString()))
                .thenAnswer(invocation -> List.copyOf(mockStore));

        return new PlanningRuleRepository(
                jdbcTemplate,
                namedParameterJdbcTemplate,
                new ObjectMapper(),
                resourcePatternResolver,
                defaultTestProperties()
        );
    }


    @Override
    protected void seedRuleEntry(String ruleCode, String stackTag, int priority, String ruleText, boolean enabled) {
        Map<String, Object> row = new HashMap<>();
        row.put("rule_code", ruleCode);
        row.put("stack_tag", stackTag);
        row.put("priority", priority);
        row.put("rule_text", ruleText);
        row.put("source", "SEED");
        row.put("observation_count", 1);
        row.put("enabled", enabled);
        mockStore.add(row);
    }

    @Test
    @DisplayName("PureMock: Should parse JSON rule groups cleanly via ResourcePatternResolver")
    void shouldParseJsonRuleGroupsFromResources() throws Exception {
        String json = """
            {
              "groupName": "mock-group",
              "rules": [
                { "code": "M-01", "stackTag": "java-spring", "priority": 10, "text": "Mock rule text" }
              ]
            }
            """;
        Resource resource = new ByteArrayResource(json.getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return "mock-rules.json";
            }
        };
        when(resourcePatternResolver.getResources(eq("classpath*:rules/*.json")))
                .thenReturn(new Resource[]{resource});

        List<PlanningRuleRepository.RuleGroup> groups = sut.loadRuleGroupsFromJson("classpath*:rules/*.json");

        assertThat(groups).hasSize(1);
        assertThat(groups.getFirst().groupName()).isEqualTo("mock-group");
        assertThat(groups.getFirst().rules())
                .extracting(PlanningRuleRepository.RuleSeed::code)
                .containsExactly("M-01");
    }

    private List<String> extractBoundStringsFromCreator(PreparedStatementCreator psc) throws Exception {
        List<String> bound = new ArrayList<>();
        PreparedStatement ps = (PreparedStatement) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                (proxy, method, args) -> {
                    if ("setString".equals(method.getName()) && args != null && args.length == 2) {
                        bound.add((String) args[1]);
                    }
                    return null;
                });
        Connection conn = (Connection) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> "prepareStatement".equals(method.getName()) ? ps : null);

        psc.createPreparedStatement(conn);
        return bound;
    }
}
