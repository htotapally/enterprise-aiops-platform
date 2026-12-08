// aiops-governance-orchestrator/src/main/java/com/enterprise/aiops/orchestrator/service/GovernanceAuditRepository.java
package com.enterprise.aiops.orchestrator.service;

import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class GovernanceAuditRepository {

    private final JdbcTemplate jdbcTemplate;

    public GovernanceAuditRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    public void ensureSchema() {
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS governance_runs (
                run_id VARCHAR(64) PRIMARY KEY,
                trace_id VARCHAR(64),
                repo_dir TEXT NOT NULL,
                goal TEXT NOT NULL,
                status VARCHAR(32) NOT NULL,
                baseline_passed BOOLEAN,
                final_passed BOOLEAN,
                audit_payload JSONB,
                created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                completed_at TIMESTAMPTZ
            )
            """);
    }

    public void recordStart(String runId, String traceId, String repoDir, String goal) {
        jdbcTemplate.update("""
            INSERT INTO governance_runs (run_id, trace_id, repo_dir, goal, status, created_at)
            VALUES (?, ?, ?, ?, 'RUNNING', NOW())
            ON CONFLICT (run_id) DO UPDATE SET trace_id = EXCLUDED.trace_id, status = 'RUNNING'
            """, runId, traceId, repoDir, goal);
    }

    public void recordCompletion(String runId, String status, boolean baselinePassed, boolean finalPassed, String auditJson) {
        jdbcTemplate.update("""
            UPDATE governance_runs
               SET status = ?,
                   baseline_passed = ?,
                   final_passed = ?,
                   audit_payload = CAST(? AS jsonb),
                   completed_at = NOW()
             WHERE run_id = ?
            """, status, baselinePassed, finalPassed, auditJson, runId);
    }
}
