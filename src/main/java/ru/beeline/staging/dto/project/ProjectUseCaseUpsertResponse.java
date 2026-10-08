/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.dto.project;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ProjectUseCaseUpsertResponse(Integer id, String code, Integer projectId, Integer useCaseBranchId,
                                           String branch) {
}
