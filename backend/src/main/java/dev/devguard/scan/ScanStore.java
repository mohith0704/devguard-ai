package dev.devguard.scan;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class ScanStore {
    private static final String UPDATE_WITH_CHECKS = """
            WITH terminal AS (%s RETURNING id, reason_code)
            INSERT INTO scan_checks (scan_id, check_id, outcome, reason_codes)
            SELECT id, check_id, 'skipped', ARRAY[reason_code]
            FROM terminal
            CROSS JOIN (VALUES ('secrets'), ('workflow-pinning'), ('dependency-osv'),
                               ('readme'), ('test-presence')) AS checks(check_id)
            """;

    private final JdbcTemplate jdbc;

    ScanStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void insert(ScanStatus scan) {
        jdbc.update("""
                INSERT INTO scans (id, repository_key, state, accepted_at, deadline_at, ruleset_version, policy_version)
                VALUES (?, ?, 'accepted', ?, ?, '1', '1')
                """, scan.id(), scan.repository(), at(scan.acceptedAt()), at(scan.deadlineAt()));
    }

    boolean claim(UUID id, Instant now) {
        return jdbc.update("""
                UPDATE scans SET state = 'running', started_at = ?
                WHERE id = ? AND state = 'accepted' AND deadline_at > ?
                """, at(now), id, at(now)) == 1;
    }

    void finish(UUID id, Instant now, ScanStatus.State state, String reason, boolean publicVerified,
                GithubClient.Pin pin) {
        if (!state.terminal() || state == ScanStatus.State.COMPLETED) {
            throw new IllegalArgumentException("Part 1 finalizes partial, failed or rejected scans only");
        }
        jdbc.update(UPDATE_WITH_CHECKS.formatted("""
                UPDATE scans SET state = ?, finished_at = ?, reason_code = ?, public_verified = ?,
                    commit_sha = ?, tree_sha = ?
                WHERE id = ? AND state = 'running' AND deadline_at > GREATEST(?, clock_timestamp())
                """), state.databaseValue(), at(now), reason, publicVerified,
                pin == null ? null : pin.commitSha(), pin == null ? null : pin.treeSha(), id, at(now));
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
                    SELECT id FROM scans WHERE finished_at <= ? ORDER BY finished_at LIMIT 100
                )
                """, at(cutoff));
    }

    void pruneRepository(String repository) {
        jdbc.update("""
                DELETE FROM scans WHERE id IN (
                    SELECT id FROM scans WHERE repository_key = ? AND public_verified AND finished_at IS NOT NULL
                    ORDER BY finished_at DESC, id DESC OFFSET 20
                )
                """, repository);
    }

    Optional<ScanStatus> find(UUID id, Instant cutoff) {
        return jdbc.query("""
                SELECT id, repository_key, state, accepted_at, deadline_at, finished_at, commit_sha, reason_code, score
                FROM scans WHERE id = ? AND (finished_at IS NULL OR finished_at > ?)
                """, (row, index) -> {
            Timestamp finished = row.getTimestamp("finished_at");
            return new ScanStatus(row.getObject("id", UUID.class), row.getString("repository_key"),
                    ScanStatus.State.valueOf(row.getString("state").toUpperCase(Locale.ROOT)),
                    row.getTimestamp("accepted_at").toInstant(), row.getTimestamp("deadline_at").toInstant(),
                    finished == null ? null : finished.toInstant(), row.getString("commit_sha"),
                    row.getString("reason_code"), row.getObject("score", Integer.class));
        }, id, at(cutoff)).stream().findFirst();
    }

    private static Timestamp at(Instant instant) {
        return Timestamp.from(instant);
    }
}
