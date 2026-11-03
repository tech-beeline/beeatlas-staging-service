/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.beeline.staging.dto.rundetails.AggregatedStageDurations;
import ru.beeline.staging.dto.scan.ChildStat;
import ru.beeline.staging.dto.scan.ScanRun;
import ru.beeline.staging.dto.scan.ScanRunDetails;
import ru.beeline.staging.dto.scan.ScanRunPage;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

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
                UNION
                SELECT s.id, elem.child_id::bigint
                FROM cte_scans s
                JOIN staging.pipeline_runs scan ON scan.id = s.id
                CROSS JOIN LATERAL jsonb_array_elements_text(scan.child_run_ids) AS elem(child_id)
            ), cte_durations AS (
                SELECT
                    sr.scan_id,
                    COALESCE(SUM(GREATEST(0, FLOOR(EXTRACT(EPOCH FROM (l.completed_at - l.started_at)) * 1000)))
                        FILTER (WHERE l.completed_at IS NOT NULL), 0)::bigint AS completed_ms,
                    COUNT(*) FILTER (WHERE l.completed_at IS NULL AND pr.completed_at IS NULL) AS running_stages,
                    COALESCE(SUM(FLOOR(EXTRACT(EPOCH FROM l.started_at) * 1000)::bigint)
                        FILTER (WHERE l.completed_at IS NULL AND pr.completed_at IS NULL), 0)::bigint
                        AS running_started_at_ms
                FROM cte_scan_runs sr
                JOIN staging.pipeline_runs pr ON pr.id = sr.run_id
                JOIN staging.pipeline_stage_logs l ON l.run_id = pr.id
                WHERE l.started_at IS NOT NULL
                GROUP BY sr.scan_id
            )
            """;

    private static final String DURATION_COLUMNS = """
                COALESCE(d.completed_ms, 0) AS completed_ms,
                COALESCE(d.running_stages, 0) AS running_stages,
                COALESCE(d.running_started_at_ms, 0) AS running_started_at_ms,
            """;

    static final String DISPLAY_IN_PROGRESS = "in_progress";
    static final String DISPLAY_COMPLETED_WITH_BLOCKED = "completed_with_blocked";
    static final String DISPLAY_COMPLETED_WITH_ERRORS = "completed_with_errors";

    private static final Set<String> TERMINAL_CHILD_STATUSES =
            Set.of("completed", "failed", "cancelled", "completed_without_publish");

    private static String blockedCountColumn(String scanIdExpr) {
        return """
                    COALESCE((
                        SELECT (l.summary_json->>'blockedCount')::bigint
                        FROM staging.pipeline_stage_logs l
                        WHERE l.run_id = %s AND l.stage_name = 'pre-adapter'
                        ORDER BY l.id DESC
                        LIMIT 1), 0) as blocked_count
                """.formatted(scanIdExpr);
    }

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
                CROSS JOIN LATERAL (
                    SELECT sa.last_run_id AS run_id
                    FROM staging.source_artifacts sa
                    WHERE sa.last_seen_scan_run_id = s.id
                    UNION
                    SELECT elem.child_id::bigint
                    FROM jsonb_array_elements_text(s.child_run_ids) AS elem(child_id)
                ) child_run
                JOIN staging.pipeline_runs r ON r.id = child_run.run_id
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
                    WHERE c.id=s.id) as child_stats_snapshot,
            """ + blockedCountColumn("s.id") + """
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
                        FROM (
                            SELECT sa.last_run_id AS run_id
                            FROM staging.source_artifacts sa
                            WHERE sa.last_seen_scan_run_id = r.id
                            UNION
                            SELECT elem.child_id::bigint
                            FROM jsonb_array_elements_text(r.child_run_ids) AS elem(child_id)
                        ) child_run
                        JOIN staging.pipeline_runs pr ON pr.id = child_run.run_id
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
                ) as child_stats_snapshot,
            """ + blockedCountColumn("r.id") + """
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
            long blockedCount = rs.getLong("blocked_count");
            String rowStatus = rs.getString("status");
            return new ScanRun(
                    rs.getLong("id"),
                    rs.getString("code"),
                    rs.getString("artifact_type"),
                    rowStatus,
                    displayStatus(rowStatus, childStatsSnapshot, blockedCount),
                    rs.getString("source_name"),
                    rs.getTimestamp("started_at").toLocalDateTime(),
                    rs.getTimestamp("completed_at") != null ? rs.getTimestamp("completed_at").toLocalDateTime() : null,
                    durationMs(rs),
                    childStats,
                    childStatsSnapshot,
                    blockedCount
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
            long blockedCount = rs.getLong("blocked_count");
            String status = rs.getString("status");
            return new ScanRunDetails(
                    rs.getLong("id"),
                    rs.getString("code"),
                    rs.getString("artifact_type"),
                    status,
                    displayStatus(status, childStatsSnapshot, blockedCount),
                    rs.getString("source_name"),
                    rs.getTimestamp("started_at").toLocalDateTime(),
                    rs.getTimestamp("completed_at") != null ? rs.getTimestamp("completed_at").toLocalDateTime() : null,
                    durationMs(rs),
                    childStats,
                    childStatsSnapshot,
                    blockedCount
            );
        }, scanId, scanId);

        return results.isEmpty() ? Optional.empty() : Optional.of(results.get(0));
    }

    private long durationMs(ResultSet rs) throws SQLException {
        return new AggregatedStageDurations(
                rs.getLong("completed_ms"),
                rs.getLong("running_stages"),
                rs.getLong("running_started_at_ms")
        ).totalMs(LocalDateTime.now());
    }

    static String displayStatus(String status, List<ChildStat> childStatsSnapshot, long blockedCount) {
        if (!"completed".equals(status)) {
            return status;
        }
        long unfinished = childStatsSnapshot.stream()
                .filter(cs -> !TERMINAL_CHILD_STATUSES.contains(cs.status()))
                .mapToLong(ChildStat::count).sum();
        if (unfinished > 0) {
            return DISPLAY_IN_PROGRESS;
        }
        if (blockedCount > 0) {
            return DISPLAY_COMPLETED_WITH_BLOCKED;
        }
        long failed = childStatsSnapshot.stream()
                .filter(cs -> "failed".equals(cs.status()))
                .mapToLong(ChildStat::count).sum();
        return failed > 0 ? DISPLAY_COMPLETED_WITH_ERRORS : "completed";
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
