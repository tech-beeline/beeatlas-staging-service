package ru.beeline.staging.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import ru.beeline.staging.dto.rundetails.PipelineRunDetails;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class PipelineRunDetailsRepositoryByArtifactTest {

    private static final String UID = "{8F2A61C4-0B7E-4d1a-9C3E-5A7B2E9D1F00}/РБС v2";

    private final RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
    private final PipelineRunDetailsRepository repository = new PipelineRunDetailsRepository(jdbc, new ObjectMapper());

    @Test
    @DisplayName("Запуски выбираются по artifact_uid без учёта регистра — под функциональный индекс lower(artifact_uid)")
    void selectsRunsByTheUidCaseInsensitively() {
        repository.findByArtifactUid(UID, null, 50, 0);

        assertThat(sql()).contains("from staging.pipeline_runs r");
        assertThat(sql()).contains("where lower(r.artifact_uid) = lower(?)");
        assertThat(sql()).doesNotContain("r.artifact_uid = ?");
        assertThat(jdbc.args).contains(UID);
    }

    @Test
    @DisplayName("Фильтр по типу — без учёта регистра, без типа — все типы")
    void filtersByTheTypeCaseInsensitivelyAndOptionally() {
        repository.findByArtifactUid(UID, "E2E-PlantUML", 50, 0);

        assertThat(sql()).contains("lower(r.artifact_type) = lower(");
        assertThat(sql()).contains("is null or lower(r.artifact_type)");
        assertThat(jdbc.args).contains("E2E-PlantUML");
    }

    @Test
    @DisplayName("Запуски в любом статусе и без сырых данных не отсекаются")
    void doesNotFilterByStatusOrRawData() {
        repository.findByArtifactUid(UID, null, 50, 0);

        assertThat(sql()).doesNotContain("r.status =");
        assertThat(sql()).doesNotContain("raw_data_ref_id is not null");
        assertThat(sql()).doesNotContain("created_by_user_id");
    }

    @Test
    @DisplayName("Дочерние запуски сканов входят в выборку, родитель виден через scanRunId")
    void keepsChildRunsOfScans() {
        repository.findByArtifactUid(UID, null, 50, 0);

        assertThat(sql()).contains("coalesce(r.parent_run_id, r.id) as scan_run_id");
        assertThat(sql()).doesNotContain("parent_run_id is null");
        assertThat(sql()).doesNotContain("parent_run_id is not null");
    }

    @Test
    @DisplayName("Запуск без конфигурации или источника не теряется")
    void keepsRunsWithoutConfigurationOrSource() {
        repository.findByArtifactUid(UID, null, 50, 0);

        assertThat(sql()).contains("left join staging.configurations c");
        assertThat(sql()).contains("left join staging.source_systems s");
    }

    @Test
    @DisplayName("Стадии отдаются, сырой контент не читается")
    void returnsStagesButNotRawContent() {
        repository.findByArtifactUid(UID, null, 50, 0);

        assertThat(sql()).contains("from staging.pipeline_stage_logs l");
        assertThat(sql()).doesNotContain("raw_content");
        assertThat(sql()).doesNotContain("raw_data_refs");
    }

    @Test
    @DisplayName("Сортировка от новых к старым, затем limit и offset")
    void ordersNewestFirstAndPages() {
        repository.findByArtifactUid(UID, null, 10, 20);

        assertThat(sql()).contains("order by r.started_at desc, r.id desc");
        assertThat(sql()).endsWith("limit ? offset ?");
        Object[] args = jdbc.args.toArray();
        assertThat(args[args.length - 2]).isEqualTo(10);
        assertThat(args[args.length - 1]).isEqualTo(20);
    }

    @Test
    @DisplayName("Что вернула БД, то и отдаётся")
    void returnsWhatTheQueryReturned() {
        PipelineRunDetails run = new PipelineRunDetails(2656311L, 2656224L, UID, "РБС", "metric-queries",
                "completed", "Sparx EA", LocalDateTime.of(2026, 9, 22, 9, 36, 33), null, null,
                0L, 326259L, 3036L, List.of());
        jdbc.result = List.of(run);

        assertThat(repository.findByArtifactUid(UID, null, 50, 0)).containsExactly(run);
    }

    private String sql() {
        return jdbc.sql.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    private static class RecordingJdbcTemplate extends JdbcTemplate {

        private String sql;
        private List<Object> args;
        private List<?> result = List.of();

        @Override
        @SuppressWarnings("unchecked")
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            this.sql = sql;
            this.args = Arrays.asList(args);
            return (List<T>) result;
        }
    }
}
