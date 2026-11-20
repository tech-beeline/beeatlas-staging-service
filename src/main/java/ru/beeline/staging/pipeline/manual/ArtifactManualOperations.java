/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.manual;

import com.fasterxml.jackson.databind.JsonNode;
import ru.beeline.staging.dto.usecase.ImportDecision;

import java.util.List;

public interface ArtifactManualOperations {

    String artifactType();

    JsonNode pauseContext(Long runId);

    default boolean pauseRequired(Long runId) {
        return pauseContext(runId) != null;
    }

    List<String> unmappedParts(Long runId);

    default boolean resolutionRequiredForApply() {
        return true;
    }

    default boolean acceptsDecisions() {
        return true;
    }

    void applyDecision(Long runId, ImportDecision decision);
}
