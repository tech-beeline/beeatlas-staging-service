/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.dto.project;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProjectUseCaseUpsertRequest(UseCase useCase, List<Call> useCaseCall, List<ReqOperation> reqOperations) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UseCase(String uid, String name, String description, String biStepCode) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Call(String operationGuid, String relatedOperationGuid, Integer order) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ReqOperation(String guid, String product, String productPlanned, String interfaceCode, String name,
                               String type, String descriptionTc, String tcCode, String descriptionOperation,
                               @JsonProperty("isPlanned") Boolean isPlanned, Integer connectionOperationId) {
    }
}
