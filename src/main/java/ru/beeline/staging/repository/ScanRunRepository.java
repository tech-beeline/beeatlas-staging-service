/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.beeline.staging.dto.scan.ChildStat;
import ru.beeline.staging.dto.scan.ScanRun;
import ru.beeline.staging.dto.scan.ScanRunDetails;
import ru.beeline.staging.dto.scan.ScanRunPage;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class ScanRunRepository {

    private static final String SCANS_WHERE_CLAUSE = """
            WHERE r.parent_run_id IS NULL
                AND (?::text IS NULL OR LOWER(r.artifact_type) = LOWER(?))
                AND (?::text IS NULL OR LOWER(s.name) = LOWER(?))
                AND (?::text IS NULL OR LOWER(r.status) = LOWER(?))
                AND (?::timestamp IS NULL OR r.started_at >= ?::timestamp)
                AND (?::timestamp IS NULL OR r.started_at <= ?::timestamp)
            """;

    private static final String COUNT_SCANS = """
            SELECT count(*)
            FROM staging.pipeline_runs r
            JOIN staging.configurations c ON c.id=r.configuration_id
            JOIN staging.source_systems s ON s.id=c.source_system_id
            """ + SCANS_WHERE_CLAUSE;

    private static final String SCAN_DURATIONS_CTES = """
            cte_scan_runs AS (
                SELECT s.id AS scan_id, s.id AS run_id
                FROM cte_scans s
                UNION
                SELECT s.id, sa.last_run_id
                FROM cte_scans s
                JOIN staging.source_artifacts sa ON sa.last_seen_scan_run_id = s.id
                WHERE sa.last_run_id IS NOT NULL
            ), cte_durations AS (
                SELECT
                    sr.scan_id,
                    CASE WHEN bool_or(pr.completed_at IS NULL) THEN NULL ELSE max(pr.completed_at) END
                        AS last_completed_at
                FROM cte_scan_runs sr
                JOIN staging.pipeline_runs pr ON pr.id = sr.run_id
                GROUP BY sr.scan_id
            )
            """;

    private static final String DURATION_COLUMNS = """
                d.last_completed_at,
            """;

    private static final String SELECT_SCAN_RUNS = """
            WITH cte_scans AS (
                SELECT
                    r.id,
                    c.code,
                    r.artifact_type,
                    r.status,
                    s.name as source_name,
                    started_at,
                    completed_at,
                    r.child_run_ids
                FROM staging.pipeline_runs r
                JOIN staging.configurations c ON c.id=r.configuration_id
                JOIN staging.source_systems s ON s.id=c.source_system_id
            """ + SCANS_WHERE_CLAUSE + """
                ORDER BY started_at DESC, r.id DESC
                LIMIT ? OFFSET ?
            ), cte_childs AS (
                SELECT
                    s.id, r.status, count(*) as cnt
                FROM cte_scans s
                JOIN staging.source_artifacts sa ON sa.last_seen_scan_run_id = s.id
                JOIN staging.pipeline_runs r ON r.id = sa.last_run_id
                GROUP BY s.id, r.status
            ), cte_childs_snapshot AS (
                SELECT
                    s.id, r.status, count(*) as cnt
                FROM cte_scans s
                CROSS JOIN LATERAL jsonb_array_elements_text(s.child_run_ids) AS elem(child_id)
                JOIN staging.pipeline_runs r ON r.id = elem.child_id::bigint
                WHERE s.child_run_ids IS NOT NULL
                GROUP BY s.id, r.status
            ), """ + SCAN_DURATIONS_CTES + """
            SELECT
                s.*,
            """ + DURATION_COLUMNS + """
                (
                    SELECT jsonb_agg(
                        jsonb_build_object(
                            'status', c.status,
                            'count', c.cnt
                        ))
                    FROM cte_childs c
                    WHERE c.id=s.id) as child_stats,
                (
                    SELECT jsonb_agg(
                        jsonb_build_object(
                            'status', c.status,
                            'count', c.cnt
                        ))
                    FROM cte_childs_snapshot c
                    WHERE c.id=s.id) as child_stats_snapshot
            FROM cte_scans s
            LEFT JOIN cte_durations d ON d.scan_id = s.id
            ORDER BY started_at DESC, s.id DESC
            """;

    private static final String SELECT_SCAN_DETAILS = """
            WITH cte_scans AS (
                SELECT r.id
                FROM staging.pipeline_runs r
                WHERE r.id = ?
                  AND r.parent_run_id IS NULL
            ), """ + SCAN_DURATIONS_CTES + """
            SELECT
                r.id,
            """ + DURATION_COLUMNS + """
                c.code,
                r.artifact_type,
                r.status,
                s.name as source_name,
                r.started_at,
                r.completed_at,
                (
                    SELECT jsonb_agg(
                        jsonb_build_object(
                            'status', child.status,
                            'count', cnt
                        )
                    )
                    FROM (
                        SELECT pr.status, count(*) as cnt
                        FROM staging.source_artifacts sa
                        JOIN staging.pipeline_runs pr ON pr.id = sa.last_run_id
                        WHERE sa.last_seen_scan_run_id = r.id
                        GROUP BY pr.status
                    ) child
                ) as child_stats,
                (
                    SELECT jsonb_agg(
                        jsonb_build_object(
                            'status', child.status,
                            'count', cnt
                        )
                    )
                    FROM (
                        SELECT pr.status, count(*) as cnt
                        FROM jsonb_array_elements_text(r.child_run_ids) AS elem(child_id)
                        JOIN staging.pipeline_runs pr ON pr.id = elem.child_id::bigint
                        GROUP BY pr.status
                    ) child
                    WHERE r.child_run_ids IS NOT NULL
                ) as child_stats_snapshot
            FROM staging.pipeline_runs r
            JOIN staging.configurations c ON c.id = r.configuration_id
            JOIN staging.source_systems s ON s.id = c.source_system_id
            LEFT JOIN cte_durations d ON d.scan_id = r.id
            WHERE r.id = ?
              AND r.parent_run_id IS NULL
            """;

    private final JdbcTemplate stagingJdbcTemplate;
    private final ObjectMapper objectMapper;

    public ScanRunRepository(@Qualifier("stagingJdbcTemplate") JdbcTemplate stagingJdbcTemplate,
                              ObjectMapper objectMapper) {
        this.stagingJdbcTemplate = stagingJdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public ScanRunPage findScans(String artifactType, String sourceName, String status,
                                  LocalDateTime dateFrom, LocalDateTime dateTo,
                                  int limit, int offset) {
        Timestamp from = dateFrom != null ? Timestamp.valueOf(dateFrom) : null;
        Timestamp to = dateTo != null ? Timestamp.valueOf(dateTo) : null;

        Long totalCount = stagingJdbcTemplate.queryForObject(COUNT_SCANS, Long.class,
                artifactType, artifactType,
                sourceName, sourceName,
                status, status,
                from, from,
                to, to);

        List<ScanRun> results = stagingJdbcTemplate.query(SELECT_SCAN_RUNS, (rs, rowNum) -> {
            List<ChildStat> childStats = parseChildStats(rs.getString("child_stats"));
            List<ChildStat> childStatsSnapshot = parseChildStats(rs.getString("child_stats_snapshot"));
            String rowStatus = rs.getString("status");
            return new ScanRun(
                    rs.getLong("id"),
                    rs.getString("code"),
                    rs.getString("artifact_type"),
                    rowStatus,
                    displayStatus(rowStatus, childStats),
                    rs.getString("source_name"),
                    rs.getTimestamp("started_at").toLocalDateTime(),
                    rs.getTimestamp("completed_at") != null ? rs.getTimestamp("completed_at").toLocalDateTime() : null,
                    durationMs(rs),
                    childStats,
                    childStatsSnapshot
            );
        }, artifactType, artifactType,
                sourceName, sourceName,
                status, status,
                from, from,
                to, to,
                limit, offset);

        return new ScanRunPage(totalCount != null ? totalCount : 0, results);
    }

    public Optional<ScanRunDetails> findScanDetails(Long scanId) {
        List<ScanRunDetails> results = stagingJdbcTemplate.query(SELECT_SCAN_DETAILS, (rs, rowNum) -> {
            List<ChildStat> childStats = parseChildStats(rs.getString("child_stats"));
            List<ChildStat> childStatsSnapshot = parseChildStats(rs.getString("child_stats_snapshot"));
            String status = rs.getString("status");
            return new ScanRunDetails(
                    rs.getLong("id"),
                    rs.getString("code"),
                    rs.getString("artifact_type"),
                    status,
                    displayStatus(status, childStats),
                    rs.getString("source_name"),
                    rs.getTimestamp("started_at").toLocalDateTime(),
                    rs.getTimestamp("completed_at") != null ? rs.getTimestamp("completed_at").toLocalDateTime() : null,
                    durationMs(rs),
                    childStats,
                    childStatsSnapshot
            );
        }, scanId, scanId);

        return results.isEmpty() ? Optional.empty() : Optional.of(results.get(0));
    }

    private long durationMs(ResultSet rs) throws SQLException {
        LocalDateTime startedAt = rs.getTimestamp("started_at").toLocalDateTime();
        Timestamp lastCompletedAt = rs.getTimestamp("last_completed_at");
        LocalDateTime end = lastCompletedAt != null ? lastCompletedAt.toLocalDateTime() : LocalDateTime.now();
        return Math.max(0, Duration.between(startedAt, end).toMillis());
    }

    private String displayStatus(String status, List<ChildStat> childStats) {
        if (!"completed".equals(status)) {
            return status;
        }
        long total = childStats.stream().mapToLong(ChildStat::count).sum();
        long terminal = childStats.stream()
                .filter(cs -> "completed".equals(cs.status()) || "failed".equals(cs.status()))
                .mapToLong(ChildStat::count).sum();
        return (total == 0 || terminal == total) ? "completed" : "in_progress";
    }

    private List<ChildStat> parseChildStats(String childStatsJson) {
        if (childStatsJson == null) {
            return List.of();
        }
        try {
            return objectMapper.readValue(childStatsJson, objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, ChildStat.class));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse child_stats JSON: " + childStatsJson, e);
        }
    }
}
