/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.dto.rundetails;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

public final class StageDurations {

    private StageDurations() {
    }

    public static LocalDateTime executionStartedAt(List<PipelineStageLogDto> stages, LocalDateTime stored,
                                                   LocalDateTime completedAt, LocalDateTime now) {
        if (stages == null || stages.isEmpty()) {
            return stored;
        }
        LocalDateTime end = completedAt != null ? completedAt : now;
        return end.minus(Duration.ofMillis(sumMs(stages, completedAt != null, now)));
    }

    static long sumMs(List<PipelineStageLogDto> stages, boolean runFinished, LocalDateTime now) {
        if (stages == null) {
            return 0;
        }
        long total = 0;
        for (PipelineStageLogDto stage : stages) {
            if (stage.startedAt() == null) {
                continue;
            }
            LocalDateTime end = stage.completedAt() != null ? stage.completedAt() : (runFinished ? null : now);
            if (end == null) {
                continue;
            }
            total += Math.max(0, Duration.between(stage.startedAt(), end).toMillis());
        }
        return total;
    }
}
