// aiops-governance-coordinator/src/main/java/com/enterprise/aiops/orchestrator/policy/GovernancePolicyEngine.java
package com.enterprise.aiops.orchestrator.policy;

import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
public class GovernancePolicyEngine {

    private final JdbcTemplate jdbcTemplate;

    public GovernancePolicyEngine(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public record PolicyProfile(
            String profileName,
            boolean requireCompile,
            boolean requireArchunit,
            boolean requireUnitTests,
            int compileWeight,
            int archunitWeight,
            int unitTestWeight,
            int minAcceptScore,
            boolean autoLearnOnPartial
    ) {}

    public record GateEvaluationInput(
            boolean compilePassed,
            boolean archunitPassed,
            boolean unitTestsPassed
    ) {}

    public record PolicyDecision(
            String profileName,
            String verdict,          // APPROVED_FULL | APPROVED_PROVISIONAL | REJECTED_FAILED
            int confidenceScore,
            int minAcceptScore,
            boolean accepted,
            boolean shouldTriggerLearning,
            List<String> failedGates,
            String rationale
    ) {}

    @PostConstruct
    public void initPolicyCatalog() {
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS governance_policies (
                profile_name VARCHAR(64) PRIMARY KEY,
                require_compile BOOLEAN NOT NULL DEFAULT TRUE,
                require_archunit BOOLEAN NOT NULL DEFAULT FALSE,
                require_unit_tests BOOLEAN NOT NULL DEFAULT FALSE,
                compile_weight INT NOT NULL DEFAULT 50,
                archunit_weight INT NOT NULL DEFAULT 30,
                unit_test_weight INT NOT NULL DEFAULT 20,
                min_accept_score INT NOT NULL DEFAULT 50,
                auto_learn_on_partial BOOLEAN NOT NULL DEFAULT TRUE,
                updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
            )
            """);

        // 1. Learning-phase profile: Compilation mandatory (50 pts), ArchUnit (30) & Tests (20) optional + auto-learn
        seedProfile(new PolicyProfile("default-learning", true, false, false, 50, 30, 20, 50, true));

        // 2. Intermediate ratchet profile: Compilation + ArchUnit mandatory (80 pts), Unit Tests optional (20)
        seedProfile(new PolicyProfile("archunit-enforced", true, true, false, 50, 30, 20, 80, true));

        // 3. Production strict profile: All 3 gates mandatory (100 pts)
        seedProfile(new PolicyProfile("strict-prod", true, true, true, 50, 30, 20, 100, true));
    }

    private void seedProfile(PolicyProfile p) {
        jdbcTemplate.update("""
            INSERT INTO governance_policies (
                profile_name, require_compile, require_archunit, require_unit_tests,
                compile_weight, archunit_weight, unit_test_weight, min_accept_score, auto_learn_on_partial
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (profile_name) DO NOTHING
            """,
                p.profileName(), p.requireCompile(), p.requireArchunit(), p.requireUnitTests(),
                p.compileWeight(), p.archunitWeight(), p.unitTestWeight(), p.minAcceptScore(), p.autoLearnOnPartial()
        );
    }

    public PolicyProfile loadProfile(String requestedProfile) {
        String name = (requestedProfile == null || requestedProfile.isBlank()) ? "default-learning" : requestedProfile;
        List<PolicyProfile> rows = jdbcTemplate.query("""
            SELECT profile_name, require_compile, require_archunit, require_unit_tests,
                   compile_weight, archunit_weight, unit_test_weight, min_accept_score, auto_learn_on_partial
              FROM governance_policies
             WHERE profile_name = ?
            """,
                (rs, rowNum) -> new PolicyProfile(
                        rs.getString("profile_name"),
                        rs.getBoolean("require_compile"),
                        rs.getBoolean("require_archunit"),
                        rs.getBoolean("require_unit_tests"),
                        rs.getInt("compile_weight"),
                        rs.getInt("archunit_weight"),
                        rs.getInt("unit_test_weight"),
                        rs.getInt("min_accept_score"),
                        rs.getBoolean("auto_learn_on_partial")
                ),
                name
        );
        return rows.isEmpty()
                ? new PolicyProfile("default-learning", true, false, false, 50, 30, 20, 50, true)
                : rows.get(0);
    }

    public PolicyDecision evaluate(String requestedProfile, GateEvaluationInput gates) {
        PolicyProfile policy = loadProfile(requestedProfile);
        List<String> failedGates = new ArrayList<>();
        if (!gates.compilePassed()) failedGates.add("COMPILE");
        if (!gates.archunitPassed()) failedGates.add("ARCHUNIT");
        if (!gates.unitTestsPassed()) failedGates.add("UNIT_TESTS");

        int score = (gates.compilePassed() ? policy.compileWeight() : 0)
                  + (gates.archunitPassed() ? policy.archunitWeight() : 0)
                  + (gates.unitTestsPassed() ? policy.unitTestWeight() : 0);

        boolean hardGateViolated =
                (policy.requireCompile() && !gates.compilePassed()) ||
                (policy.requireArchunit() && !gates.archunitPassed()) ||
                (policy.requireUnitTests() && !gates.unitTestsPassed());

        String verdict;
        boolean accepted;
        String rationale;

        if (hardGateViolated || score < policy.minAcceptScore()) {
            verdict = "REJECTED_FAILED";
            accepted = false;
            rationale = "Failed mandatory gate(s) " + failedGates + " or score " + score + " < minAcceptScore " + policy.minAcceptScore();
        } else if (failedGates.isEmpty()) {
            verdict = "APPROVED_FULL";
            accepted = true;
            rationale = "All verification gates passed (" + score + "/100).";
        } else {
            verdict = "APPROVED_PROVISIONAL";
            accepted = true;
            rationale = "Mandatory gates passed (" + score + "/" + policy.minAcceptScore() + " min); optional gate(s) " + failedGates + " queued for rule distillation.";
        }

        boolean shouldLearn = !failedGates.isEmpty() && policy.autoLearnOnPartial();

        return new PolicyDecision(
                policy.profileName(),
                verdict,
                score,
                policy.minAcceptScore(),
                accepted,
                shouldLearn,
                failedGates,
                rationale
        );
    }

    public List<Map<String, Object>> listAllProfiles() {
        return jdbcTemplate.queryForList("SELECT * FROM governance_policies ORDER BY min_accept_score ASC");
    }

    public void upsertProfile(PolicyProfile p) {
        jdbcTemplate.update("""
            INSERT INTO governance_policies (
                profile_name, require_compile, require_archunit, require_unit_tests,
                compile_weight, archunit_weight, unit_test_weight, min_accept_score, auto_learn_on_partial, updated_at
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())
            ON CONFLICT (profile_name) DO UPDATE SET
                require_compile = EXCLUDED.require_compile,
                require_archunit = EXCLUDED.require_archunit,
                require_unit_tests = EXCLUDED.require_unit_tests,
                compile_weight = EXCLUDED.compile_weight,
                archunit_weight = EXCLUDED.archunit_weight,
                unit_test_weight = EXCLUDED.unit_test_weight,
                min_accept_score = EXCLUDED.min_accept_score,
                auto_learn_on_partial = EXCLUDED.auto_learn_on_partial,
                updated_at = NOW()
            """,
                p.profileName(), p.requireCompile(), p.requireArchunit(), p.requireUnitTests(),
                p.compileWeight(), p.archunitWeight(), p.unitTestWeight(), p.minAcceptScore(), p.autoLearnOnPartial()
        );
    }
}
