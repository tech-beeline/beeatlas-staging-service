/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.publisher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertRequest;
import ru.beeline.staging.dto.usecase.UseCaseDraft;
import ru.beeline.staging.e2e.OperationCall;
import ru.beeline.staging.repository.UseCaseCanonicalRepository.StepRow;
import ru.beeline.staging.repository.UseCaseCanonicalRepository.UseCaseVersionRow;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Component
@RequiredArgsConstructor
public class UseCasePublishRequestMapper {

    private static final String CALL_STATUS_CONFIRMED = "confirmed";
    private static final String CALL_STATUS_ARCHITECT_SPECIFIED = "architect_specified";
    private static final String CALL_STATUS_PLANNED = "planned";
    private static final String CALL_STATUS_EXISTS_UNSPECIFIED = "exists_unspecified";
    private static final String CALL_STATUS_NOT_A_CALL = "not_a_call";
    private static final String STEP_REQUIREMENTS = "requirements";
    private static final String UNKNOWN_TYPE = OperationCall.UNKNOWN_TYPE;

    private final ObjectMapper objectMapper;

    public static int projectIdOf(String artifactUid) {
        int dot = artifactUid == null ? -1 : artifactUid.indexOf('.');
        try {
            int projectId = dot > 0 ? Integer.parseInt(artifactUid.substring(0, dot)) : 0;
            if (projectId > 0) {
                return projectId;
            }
        } catch (NumberFormatException ignored) {
        }
        throw new IllegalStateException("artifact_uid=" + artifactUid
                + " не начинается с id проекта: ожидается <projectId>.<uid>");
    }

    public ProjectUseCaseUpsertRequest map(UseCaseDraft draft, UseCaseVersionRow version, List<StepRow> steps) {
        Map<String, StepRow> stepsByPart = new HashMap<>();
        steps.forEach(step -> stepsByPart.put(step.extUid(), step));
        Map<String, UseCaseDraft.Participant> participants = new HashMap<>();
        draft.participants().forEach(participant -> participants.put(participant.alias(), participant));

        ProjectUseCaseUpsertRequest.UseCase useCase = new ProjectUseCaseUpsertRequest.UseCase(version.extUid(),
                version.name(), null, text(readJson(version.jsonData()), "bi_step_code"));
        List<ProjectUseCaseUpsertRequest.ReqOperation> operations = draft.operations().stream()
                .map(operation -> reqOperation(operation, stepsByPart, participants))
                .toList();
        List<ProjectUseCaseUpsertRequest.Call> calls = draft.steps().stream()
                .map(step -> new ProjectUseCaseUpsertRequest.Call(step.callerOperationId(), step.operationId(),
                        step.seq()))
                .toList();
        return new ProjectUseCaseUpsertRequest(useCase, calls, operations);
    }

    private ProjectUseCaseUpsertRequest.ReqOperation reqOperation(UseCaseDraft.Operation operation,
                                                                  Map<String, StepRow> stepsByPart,
                                                                  Map<String, UseCaseDraft.Participant> participants) {
        StepRow step = operation.partIds().stream().map(stepsByPart::get).filter(Objects::nonNull).findFirst()
                .orElse(null);
        String callStatus = step == null ? null : step.callStatus();
        boolean notACall = CALL_STATUS_NOT_A_CALL.equals(callStatus);
        String product = step == null || step.calleeOperationVersionId() == null
                ? null : blankToNull(step.productAlias());
        boolean linked = CALL_STATUS_CONFIRMED.equals(callStatus) || CALL_STATUS_ARCHITECT_SPECIFIED.equals(callStatus);
        boolean planned = CALL_STATUS_PLANNED.equals(callStatus) || (product == null && !notACall
                && !CALL_STATUS_EXISTS_UNSPECIFIED.equals(callStatus));
        String requirements = CALL_STATUS_PLANNED.equals(callStatus)
                ? text(readJson(step.jsonData()), STEP_REQUIREMENTS) : null;

        return new ProjectUseCaseUpsertRequest.ReqOperation(
                operation.operationId(),
                product,
                product == null ? plannedProductOf(operation.toAlias(), participants) : null,
                product == null || notACall ? null : step.interfaceCode(),
                nameOf(operation, step),
                Objects.requireNonNullElse(blankToNull(operation.type()), UNKNOWN_TYPE),
                null, null, requirements,
                planned,
                linked ? step.connectionOperationId() : null);
    }

    private static String nameOf(UseCaseDraft.Operation operation, StepRow step) {
        String path = blankToNull(operation.path());
        if (path != null) {
            return path;
        }
        String description = step == null ? null : blankToNull(step.name());
        return description != null ? description.trim() : operation.operationId();
    }

    private static String plannedProductOf(String alias, Map<String, UseCaseDraft.Participant> participants) {
        UseCaseDraft.Participant participant = participants.get(alias);
        String productAlias = participant == null ? null : blankToNull(participant.productAlias());
        return productAlias != null ? productAlias : blankToNull(alias);
    }

    private JsonNode readJson(String json) {
        try {
            return json == null || json.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException("Не читается json_data версии UseCase: " + json, e);
        }
    }

    private static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? blankToNull(node.get(field).asText()) : null;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
