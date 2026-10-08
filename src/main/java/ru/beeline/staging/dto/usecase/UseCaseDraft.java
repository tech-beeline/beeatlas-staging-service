/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.dto.usecase;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import ru.beeline.staging.dto.e2e.E2ePlantUmlPauseContext;

import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record UseCaseDraft(Header usecase, List<Participant> participants, List<Operation> operations,
                           List<Step> steps) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Header(String code, String name, String biStepCode, String projectCode, String branch) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Participant(String alias, String name, boolean resolved, String productAlias, String productName) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Operation(String operationId, String toAlias, String type, String path, boolean unknown,
                            String productAlias, String interfaceCode, String extUid,
                            E2ePlantUmlPauseContext.Match match, String reason, List<String> partIds,
                            Long operationVersionId) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Step(String partId, Integer seq, String scenarioType, String stepType, String name,
                       String fromAlias, String toAlias, String operationId, Long stepVersionId,
                       String callerOperationId) {
    }
}
