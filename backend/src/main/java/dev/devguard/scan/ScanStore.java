package dev.devguard.scan;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class ScanStore {
    static final int MAX_TERMINAL_SCANS = 20;
    private static final String UPDATE_WITH_CHECKS = """
            WITH terminal AS (%s RETURNING id, reason_code)
            INSERT INTO scan_checks (scan_id, check_id, outcome, reason_codes)
            SELECT id, check_id, 'skipped', ARRAY[reason_code]
            FROM terminal
            CROSS JOIN (VALUES ('secrets'), ('workflow-pinning'), ('dependency-osv'),
                               ('readme'), ('test-presence')) AS checks(check_id)
            """;

    private final JdbcTemplate jdbc;

    private final ObjectMapper json;

    ScanStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    void insert(ScanStatus scan) {
        jdbc.update("""
                INSERT INTO scans (id, repository_key, state, accepted_at, deadline_at, ruleset_version, policy_version)
                VALUES (?, ?, 'accepted', ?, ?, ?, ?)
                """, scan.id(), scan.repository(), at(scan.acceptedAt()), at(scan.deadlineAt()),
                RepositoryChecks.RULESET_VERSION, HealthScoring.VERSION);
    }

    boolean claim(UUID id, Instant now) {
        return jdbc.update("""
                UPDATE scans SET state = 'running', started_at = ?
                WHERE id = ? AND state = 'accepted' AND deadline_at > ?
                """, at(now), id, at(now)) == 1;
    }

    void finish(UUID id, Instant now, ScanStatus.State state, String reason, boolean publicVerified,
                GithubClient.Pin pin, int githubRequests) {
        if (!state.terminal() || state == ScanStatus.State.COMPLETED) {
            throw new IllegalArgumentException("Part 1 finalizes partial, failed or rejected scans only");
        }
        jdbc.update(UPDATE_WITH_CHECKS.formatted("""
                UPDATE scans SET state = ?, finished_at = ?, reason_code = ?, public_verified = ?,
                    commit_sha = ?, tree_sha = ?, scope = ?::jsonb
                WHERE id = ? AND state = 'running' AND deadline_at > GREATEST(?, clock_timestamp())
                """), state.databaseValue(), at(now), reason, publicVerified,
                pin == null ? null : pin.commitSha(), pin == null ? null : pin.treeSha(),
                encode(RepositoryChecks.emptyScope(reason, githubRequests)), id, at(now));
    }

    @Transactional(timeout = 4)
    public void finishReport(UUID id, Instant now, GithubClient.Pin pin, ScanResults.Report report) {
        HealthScoring.Breakdown score = HealthScoring.calculate(report);
        int changed = jdbc.update("""
                UPDATE scans SET state = ?, finished_at = ?, reason_code = ?, public_verified = true,
                    commit_sha = ?, tree_sha = ?, scope = ?::jsonb, score = ?, score_breakdown = ?::jsonb
                WHERE id = ? AND state = 'running' AND deadline_at > GREATEST(?, clock_timestamp())
                """, report.state().databaseValue(), at(now), report.reason(), pin.commitSha(),
                pin.treeSha(), encode(report.scope()), score == null ? null : score.value(),
                score == null ? null : encode(score), id, at(now));
        if (changed == 0) {
            return;
        }
        jdbc.update("""
                INSERT INTO scan_checks (scan_id, check_id, outcome, reason_codes, counts, paths)
                SELECT ?, id, outcome, "reasonCodes", counts, paths
                FROM jsonb_to_recordset(?::jsonb)
                    AS checks(id text, outcome text, "reasonCodes" text[], counts jsonb, paths jsonb)
                """, id, encode(report.checks()));
        jdbc.update("""
                INSERT INTO findings (scan_id, check_id, finding_key, rule_id, severity, severity_source,
                                      message_code, evidence)
                SELECT ?, "checkId", id, "ruleId", severity, "severitySource", "ruleId", evidence
                FROM jsonb_to_recordset(?::jsonb)
                    AS findings(id text, "checkId" text, "ruleId" text, severity text,
                                "severitySource" text, evidence jsonb)
                """, id, encode(report.findings()));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 4)
    public ScanResults results(UUID id, Instant cutoff) {
        ScanStatus scan = find(id, cutoff).orElseThrow(
                () -> new ApiError(404, "SCAN_NOT_FOUND", "Scan does not exist or has expired."));
        if (!scan.state().terminal()) {
            throw new ApiError(409, "SCAN_IN_PROGRESS", "Scan is still in progress.");
        }
        var checks = jdbc.query("""
                SELECT check_id, outcome, reason_codes, counts, paths FROM scan_checks
                WHERE scan_id = ? ORDER BY check_id
                """, (row, index) -> new ScanResults.Check(row.getString("check_id"), row.getString("outcome"),
                List.of((String[]) row.getArray("reason_codes").getArray()),
                decode(row.getString("counts"), new TypeReference<Map<String, Integer>>() {}),
                decode(row.getString("paths"), new TypeReference<List<String>>() {})), id);
        var findings = jdbc.query("""
                SELECT finding_key, check_id, rule_id, severity, severity_source, message_code, evidence FROM findings
                WHERE scan_id = ? ORDER BY CASE severity WHEN 'high' THEN 0 WHEN 'medium' THEN 1 ELSE 2 END,
                rule_id, finding_key
                """, (row, index) -> new ScanResults.Finding(row.getString("finding_key"), row.getString("check_id"),
                row.getString("rule_id"), row.getString("severity"), row.getString("severity_source"),
                RepositoryChecks.messageFor(row.getString("message_code")),
                decode(row.getString("evidence"), new TypeReference<ScanResults.Evidence>() {})), id);
        return jdbc.queryForObject("""
                SELECT ruleset_version, policy_version, scope, score_breakdown FROM scans WHERE id = ?
                """, (row, index) -> {
            String storedScope = row.getString("scope");
            var scope = storedScope == null ? RepositoryChecks.emptyScope(scan.reasonCode())
                    : decode(storedScope, new TypeReference<ScanResults.Scope>() {});
            String storedScore = row.getString("score_breakdown");
            var score = storedScore == null ? null
                    : decode(storedScore, new TypeReference<HealthScoring.Breakdown>() {});
            return new ScanResults(1, scan, row.getString("ruleset_version"), row.getString("policy_version"),
                    scope, checks, findings, score);
        }, id);
    }

    void expire(UUID id, Instant now) {
        jdbc.update(UPDATE_WITH_CHECKS.formatted("""
                UPDATE scans SET state = 'failed', finished_at = ?, reason_code = 'DEADLINE_EXCEEDED'
                WHERE id = ? AND finished_at IS NULL AND deadline_at <= ?
                """), at(now), id, at(now));
    }

    void expireBatch(Instant now) {
        jdbc.update(UPDATE_WITH_CHECKS.formatted("""
                UPDATE scans SET state = 'failed', finished_at = ?, reason_code = 'DEADLINE_EXCEEDED'
                WHERE id IN (
                    SELECT id FROM scans WHERE finished_at IS NULL AND deadline_at <= ?
                    ORDER BY deadline_at LIMIT 100 FOR UPDATE SKIP LOCKED
                )
                """), at(now), at(now));
    }

    void prune(Instant cutoff) {
        jdbc.update("""
                DELETE FROM scans WHERE id IN (
                    SELECT id FROM (
                        SELECT id, finished_at, row_number() OVER (
                            PARTITION BY repository_key ORDER BY finished_at DESC, id DESC
                        ) AS repository_rank
                        FROM scans WHERE finished_at IS NOT NULL
                    ) AS terminal
                    WHERE finished_at <= ? OR repository_rank > ?
                    ORDER BY finished_at, id LIMIT 100
                )
                """, at(cutoff), MAX_TERMINAL_SCANS);
    }

    void pruneRepository(String repository) {
        jdbc.update("""
                DELETE FROM scans WHERE id IN (
                    SELECT id FROM scans WHERE repository_key = ? AND finished_at IS NOT NULL
                    ORDER BY finished_at DESC, id DESC LIMIT 100 OFFSET ?
                )
                """, repository, MAX_TERMINAL_SCANS);
    }

    List<ScanStatus> history(String repository, Instant cutoff, int limit) {
        return jdbc.query("""
                SELECT id, repository_key, state, accepted_at, deadline_at, finished_at, commit_sha, reason_code, score
                FROM scans WHERE repository_key = ? AND public_verified AND finished_at > ?
                ORDER BY finished_at DESC, id DESC LIMIT ?
                """, ScanStore::scanStatus, repository, at(cutoff), Math.min(limit, MAX_TERMINAL_SCANS));
    }

    Optional<ScanStatus> find(UUID id, Instant cutoff) {
        return jdbc.query("""
                SELECT id, repository_key, state, accepted_at, deadline_at, finished_at, commit_sha, reason_code, score
                FROM scans WHERE id = ? AND (finished_at IS NULL OR finished_at > ?)
                """, ScanStore::scanStatus, id, at(cutoff)).stream().findFirst();
    }

    private static ScanStatus scanStatus(ResultSet row, int index) throws SQLException {
        Timestamp finished = row.getTimestamp("finished_at");
        return new ScanStatus(row.getObject("id", UUID.class), row.getString("repository_key"),
                ScanStatus.State.valueOf(row.getString("state").toUpperCase(Locale.ROOT)),
                row.getTimestamp("accepted_at").toInstant(), row.getTimestamp("deadline_at").toInstant(),
                finished == null ? null : finished.toInstant(), row.getString("commit_sha"),
                row.getString("reason_code"), row.getObject("score", Integer.class));
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Could not encode structured scan results");
        }
    }

    private <T> T decode(String value, TypeReference<T> type) {
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException invalid) {
            throw new org.springframework.dao.DataRetrievalFailureException("Stored scan results are invalid");
        }
    }

    private static Timestamp at(Instant instant) {
        return Timestamp.from(instant);
    }
}
