package ru.beeline.staging.dto.rundetails;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AggregatedStageDurationsTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 5, 12, 0, 0);

    @Test
    @DisplayName("Без идущих стейджей длительность — сумма завершённых")
    void returnsTheCompletedSumWhenNothingIsRunning() {
        assertThat(new AggregatedStageDurations(1_663, 0, 0).totalMs(NOW)).isEqualTo(1_663);
    }

    @Test
    @DisplayName("Идущие стейджи считаются до текущего момента, каждый от своего начала")
    void countsEveryRunningStageUntilNow() {
        long startedAtSum = epochMs(NOW.minusSeconds(10)) + epochMs(NOW.minusSeconds(30));

        assertThat(new AggregatedStageDurations(1_000, 2, startedAtSum).totalMs(NOW)).isEqualTo(41_000);
    }

    @Test
    @DisplayName("Совпадает с правилом /details для тех же стейджей")
    void matchesTheDetailsRuleForTheSameStages() {
        List<PipelineStageLogDto> stages = List.of(
                stage("2026-10-05T11:59:00", "2026-10-05T11:59:10.250"),
                stage("2026-10-05T11:59:50", null));

        AggregatedStageDurations aggregated =
                new AggregatedStageDurations(10_250, 1, epochMs(LocalDateTime.parse("2026-10-05T11:59:50")));

        assertThat(aggregated.totalMs(NOW)).isEqualTo(StageDurations.sumMs(stages, false, NOW));
    }

    @Test
    @DisplayName("Стейдж, начавшийся позже текущего момента (часы разошлись), не уменьшает сумму")
    void ignoresRunningStagesFromTheFuture() {
        long startedAtSum = epochMs(NOW.plusMinutes(5));

        assertThat(new AggregatedStageDurations(2_000, 1, startedAtSum).totalMs(NOW)).isEqualTo(2_000);
    }

    @Test
    @DisplayName("Скан без стейджей даёт ноль")
    void treatsNoStagesAsZero() {
        assertThat(new AggregatedStageDurations(0, 0, 0).totalMs(NOW)).isZero();
    }

    private static long epochMs(LocalDateTime time) {
        return time.toInstant(ZoneOffset.UTC).toEpochMilli();
    }

    private static PipelineStageLogDto stage(String startedAt, String completedAt) {
        return new PipelineStageLogDto(null, "adapter", "completed", null, null, null,
                LocalDateTime.parse(startedAt),
                completedAt == null ? null : LocalDateTime.parse(completedAt), null);
    }
}
