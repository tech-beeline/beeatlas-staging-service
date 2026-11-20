package ru.beeline.staging.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import ru.beeline.staging.dto.scan.ChildStat;
import ru.beeline.staging.dto.scan.ScanRun;
import ru.beeline.staging.dto.scan.ScanRunDetails;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ScanRunRepositoryDisplayStatusTest {

    private static final long SCAN_ID = 817701L;

    private final RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
    private final ScanRunRepository repository = new ScanRunRepository(jdbc, new ObjectMapper());

    @Test
    @DisplayName("Скан, у которого все артефакты заблокированы, не зелёный, а «0 из 0» превращается в completed_with_blocked")
    void allBlockedScanIsNotGreen() {
        assertThat(ScanRunRepository.displayStatus("completed", List.of(), 257))
                .isEqualTo(ScanRunRepository.DISPLAY_COMPLETED_WITH_BLOCKED);
    }

    @Test
    @DisplayName("Упавшие выгрузки скана дают completed_with_errors, а не completed")
    void failedChildrenAreNotGreen() {
        List<ChildStat> snapshot = List.of(new ChildStat("completed", 240L), new ChildStat("failed", 9L));

        assertThat(ScanRunRepository.displayStatus("completed", snapshot, 0))
                .isEqualTo(ScanRunRepository.DISPLAY_COMPLETED_WITH_ERRORS);
    }

    @Test
    @DisplayName("Пока выгрузки скана идут, скан in_progress — даже если есть заблокированные")
    void unfinishedChildrenWinOverBlocked() {
        List<ChildStat> snapshot = List.of(new ChildStat("completed", 10L), new ChildStat("publishing", 2L));

        assertThat(ScanRunRepository.displayStatus("completed", snapshot, 5))
                .isEqualTo(ScanRunRepository.DISPLAY_IN_PROGRESS);
    }

    @Test
    @DisplayName("Заблокированные важнее упавших")
    void blockedWinsOverFailed() {
        List<ChildStat> snapshot = List.of(new ChildStat("failed", 3L));

        assertThat(ScanRunRepository.displayStatus("completed", snapshot, 1))
                .isEqualTo(ScanRunRepository.DISPLAY_COMPLETED_WITH_BLOCKED);
    }

    @Test
    @DisplayName("cancelled и completed_without_publish — завершённые выгрузки, скан зелёный")
    void cancelledAndWithoutPublishAreTerminal() {
        List<ChildStat> snapshot = List.of(new ChildStat("completed", 5L), new ChildStat("cancelled", 1L),
                new ChildStat("completed_without_publish", 2L));

        assertThat(ScanRunRepository.displayStatus("completed", snapshot, 0)).isEqualTo("completed");
    }

    @Test
    @DisplayName("Скан без выгрузок и без блокировок — completed")
    void emptyScanIsCompleted() {
        assertThat(ScanRunRepository.displayStatus("completed", List.of(), 0)).isEqualTo("completed");
    }

    @Test
    @DisplayName("Незавершённый скан отдаёт свой статус как есть")
    void notCompletedScanKeepsItsStatus() {
        assertThat(ScanRunRepository.displayStatus("failed", List.of(), 257)).isEqualTo("failed");
        assertThat(ScanRunRepository.displayStatus("loading", List.of(), 0)).isEqualTo("loading");
    }

    @Test
    @DisplayName("/scans берёт blockedCount из последнего лога pre-adapter скана и отдаёт его в ответе")
    void scansExposeBlockedCount() throws SQLException {
        jdbc.row = row(257L, null);

        List<ScanRun> results = repository.findScans(null, null, null, null, null, 10, 0).results();

        assertThat(sql()).contains("(l.summary_json->>'blockedcount')::bigint");
        assertThat(sql()).contains("where l.run_id = s.id and l.stage_name = 'pre-adapter' order by l.id desc limit 1");
        assertThat(results).singleElement().satisfies(scan -> {
            assertThat(scan.blockedCount()).isEqualTo(257L);
            assertThat(scan.status()).isEqualTo("completed");
            assertThat(scan.displayStatus()).isEqualTo(ScanRunRepository.DISPLAY_COMPLETED_WITH_BLOCKED);
        });
    }

    @Test
    @DisplayName("/scan-details считает displayStatus по снимку скана, а не по last_seen_scan_run_id")
    void scanDetailsUseSnapshot() throws SQLException {
        jdbc.row = row(0L, "[{\"status\":\"failed\",\"count\":1}]");
        when(jdbc.row.getString("child_stats")).thenReturn("[{\"status\":\"completed\",\"count\":1}]");

        ScanRunDetails details = repository.findScanDetails(SCAN_ID).orElseThrow();

        assertThat(sql()).contains("where l.run_id = r.id and l.stage_name = 'pre-adapter'");
        assertThat(details.blockedCount()).isZero();
        assertThat(details.displayStatus()).isEqualTo(ScanRunRepository.DISPLAY_COMPLETED_WITH_ERRORS);
    }

    private String sql() {
        return jdbc.sql.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    private static ResultSet row(long blockedCount, String childStatsSnapshot) throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(SCAN_ID);
        when(rs.getString("code")).thenReturn("e2e-sequence-default");
        when(rs.getString("artifact_type")).thenReturn("e2e-sequence");
        when(rs.getString("status")).thenReturn("completed");
        when(rs.getString("source_name")).thenReturn("Sparx EA");
        when(rs.getTimestamp("started_at")).thenReturn(Timestamp.valueOf(LocalDateTime.of(2026, 10, 23, 6, 47, 47)));
        when(rs.getTimestamp("completed_at")).thenReturn(Timestamp.valueOf(LocalDateTime.of(2026, 10, 23, 6, 47, 48)));
        when(rs.getString("child_stats_snapshot")).thenReturn(childStatsSnapshot);
        when(rs.getLong("blocked_count")).thenReturn(blockedCount);
        return rs;
    }

    private static class RecordingJdbcTemplate extends JdbcTemplate {

        private String sql;
        private ResultSet row;

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            this.sql = sql;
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
            return requiredType.cast(1L);
        }
    }
}
