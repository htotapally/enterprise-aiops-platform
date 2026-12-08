// incident-triage-agent/src/main/java/com/enterprise/aiops/planner/service/IncidentFingerprintService.java
package com.enterprise.aiops.planner.service;

import com.enterprise.aiops.contracts.triage.IncidentEvent;
import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Service
public class IncidentFingerprintService {

    private final JdbcTemplate jdbcTemplate;

    public IncidentFingerprintService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    public void ensureSchema() {
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS triage_incidents (
                fingerprint VARCHAR(64) PRIMARY KEY,
                incident_id VARCHAR(64) NOT NULL,
                service_name VARCHAR(255) NOT NULL,
                repo_dir TEXT NOT NULL,
                root_exception TEXT,
                target_source_path TEXT,
                status VARCHAR(32) NOT NULL,
                plan_json JSONB,
                occurrence_count INT NOT NULL DEFAULT 1,
                first_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
            )
            """);
    }

    public String computeFingerprint(
            String serviceName,
            String rootException,
            List<String> orderedAppCallChain,
            String targetSourcePath) {
        String canonical = String.join("|",
                nullToEmpty(serviceName),
                nullToEmpty(rootException),
                String.join("->", orderedAppCallChain == null ? List.of() : orderedAppCallChain),
                nullToEmpty(targetSourcePath)
        );
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * Records or increments the incident fingerprint.
     * Returns true if this is a brand-new incident requiring plan synthesis.
     */
    public boolean registerIfNew(IncidentEvent event, boolean forceReplan) {
        int updated = jdbcTemplate.update("""
            UPDATE triage_incidents
               SET occurrence_count = occurrence_count + 1,
                   last_seen_at = NOW()
             WHERE fingerprint = ?
            """, event.fingerprint());

        if (updated > 0) {
            return forceReplan;
        }

        jdbcTemplate.update("""
            INSERT INTO triage_incidents
                (fingerprint, incident_id, service_name, repo_dir, root_exception, target_source_path, status, first_seen_at, last_seen_at)
            VALUES (?, ?, ?, ?, ?, ?, 'PLANNING', NOW(), NOW())
            """,
                event.fingerprint(),
                event.incidentId() != null ? event.incidentId() : "inc-" + UUID.randomUUID().toString().substring(0, 8),
                event.serviceName(),
                event.repoDir(),
                event.rootException(),
                event.targetSourcePath()
        );
        return true;
    }

    public void markPlanGenerated(String fingerprint, String planJson, String status) {
        jdbcTemplate.update("""
            UPDATE triage_incidents
               SET plan_json = CAST(? AS jsonb),
                   status = ?,
                   last_seen_at = NOW()
             WHERE fingerprint = ?
            """, planJson, status, fingerprint);
    }

    public IncidentEvent createEvent(
            String serviceName,
            String repoDir,
            String rootException,
            String message,
            List<String> appCallChain,
            String targetSourcePath) {
        String fp = computeFingerprint(serviceName, rootException, appCallChain, targetSourcePath);
        return new IncidentEvent(
                "inc-" + fp.substring(0, 12),
                fp,
                serviceName,
                repoDir,
                rootException,
                message,
                appCallChain,
                targetSourcePath,
                Instant.now()
        );
    }

    private String nullToEmpty(String s) {
        return s == null ? "" : s.trim();
    }
}
