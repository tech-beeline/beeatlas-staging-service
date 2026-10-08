/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.dto.pipelinerun;

import com.fasterxml.jackson.databind.JsonNode;

public record UseCaseMappingResponse(
        Long runId,
        String status,
        JsonNode result) {
}
