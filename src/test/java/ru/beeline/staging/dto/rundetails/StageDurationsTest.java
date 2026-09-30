package ru.beeline.staging.dto.rundetails;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class StageDurationsTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 30, 12, 0, 0);

    @Test
    @DisplayName("Длительность рана — сумма длительностей стейджей, время в очереди не входит")
    void sumsStageDurations() {
        List<PipelineStageLogDto> stages = List.of(
                stage("completed", "2026-08-31T11:14:10.181", "2026-08-31T11:14:11.656"),
                stage("completed", "2026-08-31T11:14:11.687", "2026-08-31T11:14:11.736"),
                stage("completed", "2026-08-31T11:14:11.808", "2026-08-31T11:14:11.887"),
                stage("completed", "2026-08-31T11:14:11.921", "2026-08-31T11:14:11.981"));

        assertThat(StageDurations.sumMs(stages, true, NOW)).isEqualTo(1475 + 49 + 79 + 60);
    }

    @Test
    @DisplayName("Стейджи всех попыток повторного рана суммируются, паузы между попытками — нет")
    void sumsStagesOfEveryAttemptWithoutGapsBetweenThem() {
        List<PipelineStageLogDto> stages = List.of(
                stage("failed", "2026-09-01T10:00:00", "2026-09-01T10:00:02"),
                stage("completed", "2026-09-02T10:00:00", "2026-09-02T10:00:03"));

        assertThat(StageDurations.sumMs(stages, true, NOW)).isEqualTo(5_000);
    }

    @Test
    @DisplayName("Незакрытый стейдж завершённого рана — след упавшего пода — не учитывается")
    void skipsAnOrphanStageOfAFinishedRun() {
        List<PipelineStageLogDto> stages = List.of(
                stage("running", "2026-09-01T10:00:00", null),
                stage("completed", "2026-09-01T10:06:00", "2026-09-01T10:06:02"));

        assertThat(StageDurations.sumMs(stages, true, NOW)).isEqualTo(2_000);
    }

    @Test
    @DisplayName("Идущий стейдж незавершённого рана учитывается до текущего момента")
    void countsTheRunningStageOfAnActiveRunUntilNow() {
        List<PipelineStageLogDto> stages = List.of(
                stage("completed", "2026-09-30T11:59:00", "2026-09-30T11:59:10"),
                stage("running", "2026-09-30T11:59:50", null));

        assertThat(StageDurations.sumMs(stages, false, NOW)).isEqualTo(20_000);
    }

    @Test
    @DisplayName("Ран без стейджей и стейдж без времени начала дают ноль")
    void treatsMissingDataAsZero() {
        assertThat(StageDurations.sumMs(List.of(), true, NOW)).isZero();
        assertThat(StageDurations.sumMs(null, false, NOW)).isZero();
        assertThat(StageDurations.sumMs(List.of(stage("completed", null, "2026-09-30T11:00:00")), true, NOW))
                .isZero();
    }

    @Test
    @DisplayName("Конец раньше начала (часы разошлись) не уменьшает сумму")
    void ignoresNegativeStageDurations() {
        List<PipelineStageLogDto> stages = List.of(
                stage("failed", "2026-09-01T13:00:00", "2026-09-01T10:00:00"),
                stage("completed", "2026-09-01T10:00:00", "2026-09-01T10:00:01"));

        assertThat(StageDurations.sumMs(stages, true, NOW)).isEqualTo(1_000);
    }

    @Test
    @DisplayName("executionStartedAt отдаётся так, что completedAt − executionStartedAt равно сумме стейджей")
    void shiftsExecutionStartSoThatTheFrontendDurationEqualsTheStageSum() {
        List<PipelineStageLogDto> stages = List.of(
                stage("completed", "2026-08-31T11:14:10.181", "2026-08-31T11:14:11.656"),
                stage("completed", "2026-08-31T11:14:11.687", "2026-08-31T11:14:11.736"),
                stage("completed", "2026-08-31T11:14:11.808", "2026-08-31T11:14:11.887"),
                stage("completed", "2026-08-31T11:14:11.921", "2026-08-31T11:14:11.981"));
        LocalDateTime completedAt = LocalDateTime.parse("2026-08-31T11:14:12.020");

        LocalDateTime executionStartedAt = StageDurations.executionStartedAt(stages, null, completedAt, NOW);

        assertThat(Duration.between(executionStartedAt, completedAt).toMillis()).isEqualTo(1663);
    }

    @Test
    @DisplayName("У идущего рана executionStartedAt сдвинут от текущего момента на сумму стейджей")
    void shiftsExecutionStartFromNowForAnActiveRun() {
        List<PipelineStageLogDto> stages = List.of(
                stage("completed", "2026-09-30T11:59:00", "2026-09-30T11:59:10"),
                stage("running", "2026-09-30T11:59:50", null));

        assertThat(StageDurations.executionStartedAt(stages, null, null, NOW))
                .isEqualTo(LocalDateTime.parse("2026-09-30T11:59:40"));
    }

    @Test
    @DisplayName("Без стейджей отдаётся сохранённое значение executionStartedAt")
    void keepsTheStoredValueWhenThereAreNoStages() {
        LocalDateTime stored = LocalDateTime.parse("2026-09-30T11:00:00");

        assertThat(StageDurations.executionStartedAt(List.of(), stored, NOW, NOW)).isEqualTo(stored);
        assertThat(StageDurations.executionStartedAt(null, null, null, NOW)).isNull();
    }

    private static PipelineStageLogDto stage(String status, String startedAt, String completedAt) {
        return new PipelineStageLogDto(null, "adapter", status, null, null, null,
                startedAt == null ? null : LocalDateTime.parse(startedAt),
                completedAt == null ? null : LocalDateTime.parse(completedAt), null);
    }
}
