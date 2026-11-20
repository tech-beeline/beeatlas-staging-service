package ru.beeline.staging.dto.beeatlas;

public record BeeAtlasMergeRequest(
        String artifactType,
        String artifactUid,
        String sourceBranch,
        String targetBranch
) {}
