/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.dto.rundetails;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

public record AggregatedStageDurations(long completedMs, long runningStages, long runningStartedAtEpochMs) {

    public long totalMs(LocalDateTime now) {
        long nowMs = now.toInstant(ZoneOffset.UTC).toEpochMilli();
        return completedMs + Math.max(0, runningStages * nowMs - runningStartedAtEpochMs);
    }
}
