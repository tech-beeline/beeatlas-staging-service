/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.dto.rundetails;

import java.time.LocalDateTime;
import java.util.List;

public record PipelineRunDetails(
        Long runId,
        Long scanRunId,
        String artifactUid,
        String artifactName,
        String artifactType,
        String status,
        String sourceName,
        LocalDateTime startedAt,
        LocalDateTime executionStartedAt,
        LocalDateTime completedAt,
        long durationMs,
        Long rawDataRefId,
        Long batch,
        List<PipelineStageLogDto> stages
) {}
