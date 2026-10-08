/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.dto.usecase;

import com.fasterxml.jackson.annotation.JsonInclude;
import ru.beeline.staging.dto.e2e.E2ePlantUmlPauseContext;

import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record UseCasePauseContext(Header usecase, String branch, List<Participant> participants,
                                  List<Operation> operations) {

    public static final String MATCHED = "matched";
    public static final String ARCHITECT_SPECIFIED = "architect_specified";
    public static final String PLANNED = "planned";
    public static final String UNMAPPED = "unmapped";
    public static final String NOT_A_CALL = "not_a_call";
    public static final String SOURCE_AUTO = "auto";
    public static final String SOURCE_CMDB = "cmdb";
    public static final String SOURCE_ARCHITECT = "architect_decision";
    public static final String SOURCE_NOT_A_CALL = "not_a_call";

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Header(String code, String name, String biStepCode, String projectCode) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Participant(String alias, String name, boolean resolved, String productAlias, String productName,
                              String source) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Operation(String operationId, String toAlias, String type, String path, boolean unknown,
                            String status, String source, String reason, String suggestion,
                            OperationVersion operation, ConnectionOperation connectionOperation,
                            E2ePlantUmlPauseContext.Match candidate, List<Step> steps) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OperationVersion(Long operationVersionId, String name, String type, String interfaceCode,
                                   String interfaceName, String containerCode, String productAlias,
                                   String productName) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ConnectionOperation(Integer id, String operationType, String operationName, String interfaceCode,
                                      String containerCode, String productAlias) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Step(String partId, Integer seq, String scenarioType, String stepType, String name,
                       String fromAlias, Long stepVersionId) {
    }
}
