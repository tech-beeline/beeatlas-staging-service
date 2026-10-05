package ru.beeline.staging.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import ru.beeline.staging.dto.scan.ScanRun;
import ru.beeline.staging.dto.scan.ScanRunDetails;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ScanRunRepositoryDurationTest {

    private static final long SCAN_ID = 2106757L;

    private final RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
    private final ScanRunRepository repository = new ScanRunRepository(jdbc, new ObjectMapper());

    @Test
    @DisplayName("В длительность скана входят его собственные стейджи и стейджи выгрузок из списка скана")
    void sumsTheScanItselfAndItsListedChildRuns() {
        repository.findScans(null, null, null, null, null, 10, 0);

        assertThat(sql()).contains("select s.id as scan_id, s.id as run_id from cte_scans s");
        assertThat(sql()).contains("join staging.source_artifacts sa on sa.last_seen_scan_run_id = s.id");
        assertThat(sql()).contains("sa.last_run_id is not null");
        assertThat(sql()).contains("join staging.pipeline_runs pr on pr.id = sr.run_id");
        assertThat(sql()).contains("join staging.pipeline_stage_logs l on l.run_id = pr.id");
        assertThat(sql()).doesNotContain("child_run_ids) as elem(child_id) join staging.pipeline_stage_logs");
    }

    @Test
    @DisplayName("Стейдж без started_at не учитывается, незавершённый — только у незавершённого рана")
    void appliesTheDetailsRuleToStages() {
        repository.findScans(null, null, null, null, null, 10, 0);

        assertThat(sql()).contains("where l.started_at is not null");
        assertThat(sql()).contains("filter (where l.completed_at is not null)");
        assertThat(sql()).contains("filter (where l.completed_at is null and pr.completed_at is null)");
        assertThat(sql()).contains("greatest(0,");
    }

    @Test
    @DisplayName("Скан без стейджей и выгрузок не теряется и получает ноль")
    void keepsScansWithoutStages() {
        repository.findScans(null, null, null, null, null, 10, 0);

        assertThat(sql()).contains("left join cte_durations d on d.scan_id = s.id");
        assertThat(sql()).contains("coalesce(d.completed_ms, 0) as completed_ms");
    }

    @Test
    @DisplayName("Фильтры и пагинация /scans не изменились")
    void keepsScansFiltersAndPaging() {
        repository.findScans("E2E-PlantUML", "Sparx EA", "completed", null, null, 10, 20);

        assertThat(jdbc.args).containsExactly("E2E-PlantUML", "E2E-PlantUML", "Sparx EA", "Sparx EA",
                "completed", "completed", null, null, null, null, 10, 20);
    }

    @Test
    @DisplayName("/scans отдаёт durationMs из агрегата стейджей")
    void mapsDurationIntoScans() throws SQLException {
        jdbc.row = row(1_663L);

        List<ScanRun> results = repository.findScans(null, null, null, null, null, 10, 0).results();

        assertThat(results).singleElement().satisfies(scan -> {
            assertThat(scan.durationMs()).isEqualTo(1_663L);
            assertThat(scan.startedAt()).isEqualTo(LocalDateTime.of(2026, 9, 10, 7, 58, 13));
            assertThat(scan.completedAt()).isEqualTo(LocalDateTime.of(2026, 9, 10, 7, 58, 14));
        });
    }

    @Test
    @DisplayName("/scan-details считает длительность тем же агрегатом для одного скана")
    void sumsDurationForScanDetails() throws SQLException {
        jdbc.row = row(48_213L);

        ScanRunDetails details = repository.findScanDetails(SCAN_ID).orElseThrow();

        assertThat(details.durationMs()).isEqualTo(48_213L);
        assertThat(sql()).contains("join staging.source_artifacts sa on sa.last_seen_scan_run_id = s.id");
        assertThat(sql()).contains("left join cte_durations d on d.scan_id = r.id");
        assertThat(sql()).contains("r.parent_run_id is null");
        assertThat(jdbc.args).containsOnly(SCAN_ID);
    }

    private String sql() {
        return jdbc.sql.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    private static ResultSet row(long completedMs) throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(SCAN_ID);
        when(rs.getString("code")).thenReturn("sparx");
        when(rs.getString("artifact_type")).thenReturn("e2e-sequence");
        when(rs.getString("status")).thenReturn("completed");
        when(rs.getString("source_name")).thenReturn("Sparx EA");
        when(rs.getTimestamp("started_at")).thenReturn(Timestamp.valueOf(LocalDateTime.of(2026, 9, 10, 7, 58, 13)));
        when(rs.getTimestamp("completed_at")).thenReturn(Timestamp.valueOf(LocalDateTime.of(2026, 9, 10, 7, 58, 14)));
        when(rs.getLong("completed_ms")).thenReturn(completedMs);
        when(rs.getLong("running_stages")).thenReturn(0L);
        when(rs.getLong("running_started_at_ms")).thenReturn(0L);
        return rs;
    }

    private static class RecordingJdbcTemplate extends JdbcTemplate {

        private String sql;
        private List<Object> args;
        private ResultSet row;

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            this.sql = sql;
            this.args = Arrays.asList(args);
            List<T> results = new ArrayList<>();
            if (row != null) {
                try {
                    results.add(rowMapper.mapRow(row, 0));
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            }
            return results;
        }

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            return requiredType.cast(row != null ? 1L : 0L);
        }
    }
}
