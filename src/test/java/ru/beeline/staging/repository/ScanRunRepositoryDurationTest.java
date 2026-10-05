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
    private static final LocalDateTime STARTED_AT = LocalDateTime.of(2026, 9, 10, 7, 58, 13);
    private static final LocalDateTime COMPLETED_AT = LocalDateTime.of(2026, 9, 10, 7, 58, 14);

    private final RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
    private final ScanRunRepository repository = new ScanRunRepository(jdbc, new ObjectMapper());

    @Test
    @DisplayName("Конец интервала берётся по самому скану и выгрузкам из его списка")
    void takesTheScanItselfAndItsListedChildRuns() {
        repository.findScans(null, null, null, null, null, 10, 0);

        assertThat(sql()).contains("select s.id as scan_id, s.id as run_id from cte_scans s");
        assertThat(sql()).contains("join staging.source_artifacts sa on sa.last_seen_scan_run_id = s.id");
        assertThat(sql()).contains("sa.last_run_id is not null");
        assertThat(sql()).contains("join staging.pipeline_runs pr on pr.id = sr.run_id");
        assertThat(sql()).doesNotContain("pipeline_stage_logs");
    }

    @Test
    @DisplayName("Пока скан или хоть одна выгрузка не завершены, конца интервала нет")
    void leavesTheIntervalOpenWhileAnyRunIsUnfinished() {
        repository.findScans(null, null, null, null, null, 10, 0);

        assertThat(sql()).contains(
                "case when bool_or(pr.completed_at is null) then null else max(pr.completed_at) end as last_completed_at");
        assertThat(sql()).contains("left join cte_durations d on d.scan_id = s.id");
    }

    @Test
    @DisplayName("Фильтры и пагинация /scans не изменились")
    void keepsScansFiltersAndPaging() {
        repository.findScans("E2E-PlantUML", "Sparx EA", "completed", null, null, 10, 20);

        assertThat(jdbc.args).containsExactly("E2E-PlantUML", "E2E-PlantUML", "Sparx EA", "Sparx EA",
                "completed", "completed", null, null, null, null, 10, 20);
    }

    @Test
    @DisplayName("/scans: длительность — от старта скана до завершения последней выгрузки, startedAt и completedAt как были")
    void mapsTheIntervalUntilTheLastChildRunCompleted() throws SQLException {
        jdbc.row = row(STARTED_AT, LocalDateTime.of(2026, 9, 10, 7, 59, 1, 213_000_000));

        List<ScanRun> results = repository.findScans(null, null, null, null, null, 10, 0).results();

        assertThat(results).singleElement().satisfies(scan -> {
            assertThat(scan.durationMs()).isEqualTo(48_213L);
            assertThat(scan.startedAt()).isEqualTo(STARTED_AT);
            assertThat(scan.completedAt()).isEqualTo(COMPLETED_AT);
        });
    }

    @Test
    @DisplayName("/scans: незавершённый процесс считается до текущего момента")
    void countsAnUnfinishedProcessUntilNow() throws SQLException {
        jdbc.row = row(LocalDateTime.now().minusMinutes(1), null);

        ScanRun scan = repository.findScans(null, null, null, null, null, 10, 0).results().get(0);

        assertThat(scan.durationMs()).isBetween(60_000L, 70_000L);
    }

    @Test
    @DisplayName("Конец раньше начала (часы разошлись) даёт ноль, а не отрицательную длительность")
    void neverReturnsANegativeDuration() throws SQLException {
        jdbc.row = row(STARTED_AT, STARTED_AT.minusSeconds(5));

        assertThat(repository.findScans(null, null, null, null, null, 10, 0).results().get(0).durationMs()).isZero();
    }

    @Test
    @DisplayName("/scan-details считает длительность тем же интервалом для одного скана")
    void mapsTheIntervalIntoScanDetails() throws SQLException {
        jdbc.row = row(STARTED_AT, LocalDateTime.of(2026, 9, 10, 7, 59, 1, 213_000_000));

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

    private static ResultSet row(LocalDateTime startedAt, LocalDateTime lastCompletedAt) throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(SCAN_ID);
        when(rs.getString("code")).thenReturn("sparx");
        when(rs.getString("artifact_type")).thenReturn("e2e-sequence");
        when(rs.getString("status")).thenReturn("completed");
        when(rs.getString("source_name")).thenReturn("Sparx EA");
        when(rs.getTimestamp("started_at")).thenReturn(Timestamp.valueOf(startedAt));
        when(rs.getTimestamp("completed_at")).thenReturn(Timestamp.valueOf(COMPLETED_AT));
        when(rs.getTimestamp("last_completed_at"))
                .thenReturn(lastCompletedAt != null ? Timestamp.valueOf(lastCompletedAt) : null);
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
