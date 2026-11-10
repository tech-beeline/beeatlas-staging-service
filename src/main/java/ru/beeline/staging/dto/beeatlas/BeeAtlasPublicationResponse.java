package ru.beeline.staging.dto.beeatlas;

import java.time.LocalDateTime;

public record BeeAtlasPublicationResponse(
        Long id,
        Long pipelineRunId,
        String artifactType,
        String artifactUid,
        String sourceBranch,
        String targetBranch,
        Integer createdByUserId,
        LocalDateTime publishedAt,
        Long rawDataRefId
) {}
