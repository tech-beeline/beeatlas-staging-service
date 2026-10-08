/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.manual;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.canonical.OperationVersion;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.dto.usecase.ImportDecision;
import ru.beeline.staging.dto.usecase.UseCaseDraft;
import ru.beeline.staging.dto.usecase.UseCasePauseContext;
import ru.beeline.staging.exception.PipelineRunBadRequestException;
import ru.beeline.staging.exception.PipelineRunConflictException;
import ru.beeline.staging.exception.PipelineRunNotFoundException;
import ru.beeline.staging.pipeline.saver.JsonDataValidator;
import ru.beeline.staging.repository.ImportDecisionRepository;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.UseCaseCanonicalRepository;
import ru.beeline.staging.repository.UseCaseCanonicalRepository.StepRow;
import ru.beeline.staging.repository.UseCaseCanonicalRepository.UseCaseVersionRow;
import ru.beeline.staging.repository.canonical.OperationVersionRepository;
import ru.beeline.staging.service.ArtifactNoticeService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;

@Slf4j
@Component
@RequiredArgsConstructor
public class UseCaseManualOperations implements ArtifactManualOperations {

    public static final String ARTIFACT_TYPE = "usecase";
    public static final String CALL_STATUS_ARCHITECT_SPECIFIED = "architect_specified";
    public static final String CALL_STATUS_PLANNED = "planned";

    private static final String DECISION_MAP_EXISTING = "usecase.saver.decision.map_existing";
    private static final String DECISION_PLANNED = "usecase.saver.decision.planned";
    private static final String DECISION_FAILED = "usecase.saver.decision.apply_failed";
    private static final String CALL_STATUS_CONFIRMED = "confirmed";
    private static final String SUGGESTION_MAP_OR_PLAN = "map_existing | planned";
    private static final String SUGGESTION_PRODUCT_OR_PLAN = "product | planned";

    private final UseCaseCanonicalRepository canonicalRepository;
    private final OperationVersionRepository operationVersionRepository;
    private final PipelineRunRepository      pipelineRunRepository;
    private final ArtifactNoticeService      noticeService;
    private final ImportDecisionRepository   importDecisionRepository;
    private final ObjectMapper               objectMapper;

    @Override
    public String artifactType() {
        return ARTIFACT_TYPE;
    }

    @Override
    public boolean resolutionRequiredForApply() {
        return false;
    }

    @Override
    public JsonNode pauseContext(Long runId) {
        UseCaseDraft draft = pipelineRunRepository.findById(runId).map(this::draftOf).orElse(null);
        if (draft == null) {
            return null;
        }
        UseCaseVersionRow version = canonicalRepository.findVersionByRunId(runId).orElse(null);
        if (version == null) {
            return null;
        }
        Map<String, StepRow> stepsByPart = new HashMap<>();
        canonicalRepository.findSteps(version.id()).forEach(step -> stepsByPart.put(step.extUid(), step));
        Map<String, UseCaseDraft.Step> draftSteps = new HashMap<>();
        draft.steps().forEach(step -> draftSteps.put(step.partId(), step));

        List<UseCasePauseContext.Operation> operations = draft.operations().stream()
                .map(operation -> operation(operation, stepsByPart, draftSteps))
                .toList();
        List<UseCasePauseContext.Participant> participants = participants(draft, productDecisions(runId),
                nonCallOnlyAliases(operations));

        UseCasePauseContext.Header header = new UseCasePauseContext.Header(version.extUid(), version.name(),
                text(readJson(version.jsonData()), "bi_step_code"), version.projectCode());
        return objectMapper.valueToTree(new UseCasePauseContext(header, version.branchName(), participants,
                operations));
    }

    UseCaseDraft draftOf(PipelineRun run) {
        if (run.getDraftJson() == null || run.getDraftJson().isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(run.getDraftJson(), UseCaseDraft.class);
        } catch (Exception e) {
            log.warn("draft_json запуска {} не читается как контекст сверки UseCase", run.getId(), e);
            return null;
        }
    }

    private Map<String, JsonNode> productDecisions(Long runId) {
        Map<String, JsonNode> byParticipant = new HashMap<>();
        for (ImportDecision decision : importDecisionRepository.findByRunId(runId)) {
            if (UseCaseMappingService.DECISION_PRODUCT.equals(decision.decisionType())
                    && decision.partId() != null
                    && decision.partId().startsWith(UseCaseMappingService.PARTICIPANT_PREFIX)) {
                byParticipant.put(decision.partId().substring(UseCaseMappingService.PARTICIPANT_PREFIX.length()),
                        readJson(decision.targetJson()));
            }
        }
        return byParticipant;
    }

    private static Set<String> nonCallOnlyAliases(List<UseCasePauseContext.Operation> operations) {
        Map<String, Boolean> onlyNonCalls = new HashMap<>();
        for (UseCasePauseContext.Operation operation : operations) {
            if (operation.toAlias() == null) {
                continue;
            }
            boolean nonCall = UseCasePauseContext.NOT_A_CALL.equals(operation.status());
            onlyNonCalls.merge(operation.toAlias(), nonCall, Boolean::logicalAnd);
        }
        Set<String> aliases = new HashSet<>();
        onlyNonCalls.forEach((alias, nonCall) -> {
            if (nonCall) {
                aliases.add(alias);
            }
        });
        return aliases;
    }

    private static List<UseCasePauseContext.Participant> participants(UseCaseDraft draft,
                                                                      Map<String, JsonNode> productDecisions,
                                                                      Set<String> nonCallOnlyAliases) {
        List<UseCasePauseContext.Participant> participants = new ArrayList<>();
        for (UseCaseDraft.Participant participant : draft.participants()) {
            JsonNode decision = productDecisions.get(participant.alias());
            if (decision != null) {
                participants.add(new UseCasePauseContext.Participant(participant.alias(), participant.name(), true,
                        text(decision, "productAlias"), text(decision, "productName"),
                        UseCasePauseContext.SOURCE_ARCHITECT));
            } else if (!participant.resolved() && nonCallOnlyAliases.contains(participant.alias())) {
                participants.add(new UseCasePauseContext.Participant(participant.alias(), participant.name(), true,
                        null, null, UseCasePauseContext.SOURCE_NOT_A_CALL));
            } else {
                participants.add(new UseCasePauseContext.Participant(participant.alias(), participant.name(),
                        participant.resolved(), participant.productAlias(), participant.productName(),
                        participant.resolved() ? UseCasePauseContext.SOURCE_CMDB : null));
            }
        }
        return participants;
    }

    private UseCasePauseContext.Operation operation(UseCaseDraft.Operation operation, Map<String, StepRow> stepsByPart,
                                                    Map<String, UseCaseDraft.Step> draftSteps) {
        List<StepRow> rows = operation.partIds().stream().map(stepsByPart::get).filter(Objects::nonNull).toList();
        StepRow first = rows.isEmpty() ? null : rows.get(0);
        String status = statusOf(first == null ? null : first.callStatus());
        boolean unmapped = UseCasePauseContext.UNMAPPED.equals(status);
        Long operationVersionId = first == null ? null : first.calleeOperationVersionId();

        String source = null;
        if (UseCasePauseContext.MATCHED.equals(status)) {
            source = UseCasePauseContext.SOURCE_AUTO;
        } else if (!unmapped) {
            source = UseCasePauseContext.SOURCE_ARCHITECT;
        }
        String reason = null;
        String suggestion = null;
        if (unmapped) {
            String stepReason = first == null ? null : text(readJson(first.jsonData()), "reason");
            reason = stepReason != null ? stepReason : operation.reason();
            suggestion = operationVersionId != null ? SUGGESTION_MAP_OR_PLAN : SUGGESTION_PRODUCT_OR_PLAN;
        }

        UseCasePauseContext.OperationVersion version = operationVersionId == null ? null
                : new UseCasePauseContext.OperationVersion(operationVersionId, first.operationName(),
                first.operationType(), first.interfaceCode(), first.interfaceName(), first.containerCode(),
                first.productAlias(), first.productName());

        UseCasePauseContext.ConnectionOperation connection = null;
        if ((UseCasePauseContext.MATCHED.equals(status) || UseCasePauseContext.ARCHITECT_SPECIFIED.equals(status))
                && first.connectionOperationId() != null) {
            JsonNode matched = readJson(first.matchedOperationJson());
            connection = new UseCasePauseContext.ConnectionOperation(first.connectionOperationId(),
                    text(matched, "type"), text(matched, "name"), text(matched, "interfaceCode"),
                    text(matched, "containerCode"), text(matched, "productAlias"));
        }

        List<UseCasePauseContext.Step> steps = new ArrayList<>();
        for (String partId : operation.partIds()) {
            UseCaseDraft.Step step = draftSteps.get(partId);
            StepRow row = stepsByPart.get(partId);
            if (step != null) {
                steps.add(new UseCasePauseContext.Step(partId, step.seq(), step.scenarioType(), step.stepType(),
                        step.name(), step.fromAlias(), row != null ? row.id() : step.stepVersionId()));
            }
        }

        return new UseCasePauseContext.Operation(operation.operationId(), operation.toAlias(), operation.type(),
                operation.path(), operation.unknown(), status, source, reason, suggestion, version, connection,
                operation.match(), steps);
    }

    private static String statusOf(String callStatus) {
        if (callStatus == null) {
            return UseCasePauseContext.UNMAPPED;
        }
        return switch (callStatus) {
            case CALL_STATUS_CONFIRMED -> UseCasePauseContext.MATCHED;
            case CALL_STATUS_ARCHITECT_SPECIFIED -> UseCasePauseContext.ARCHITECT_SPECIFIED;
            case CALL_STATUS_PLANNED -> UseCasePauseContext.PLANNED;
            default -> callStatus;
        };
    }

    @Override
    public List<String> unmappedParts(Long runId) {
        UseCaseVersionRow version = canonicalRepository.findVersionByRunId(runId).orElse(null);
        if (version == null) {
            return List.of();
        }
        return canonicalRepository.findSteps(version.id()).stream()
                .filter(step -> step.callStatus() == null)
                .map(StepRow::extUid)
                .toList();
    }

    @Override
    @Transactional
    public void applyDecision(Long runId, ImportDecision decision) {
        PipelineRun run = pipelineRunRepository.findById(runId)
                .orElseThrow(() -> new NoSuchElementException("PipelineRun not found: " + runId));
        UseCaseVersionRow version = canonicalRepository.findVersionByRunId(runId)
                .orElseThrow(() -> new PipelineRunNotFoundException(
                        "Для запуска не записана версия UseCase: runId=" + runId));
        StepRow step = canonicalRepository.findSteps(version.id()).stream()
                .filter(candidate -> decision.partId().equals(candidate.extUid()))
                .findFirst()
                .orElseThrow(() -> new PipelineRunNotFoundException("Часть не найдена в контексте паузы: runId="
                        + runId + " partId=" + decision.partId()));

        try {
            requireFreshContext(step, readJson(decision.targetJson()));
            if (ImportDecision.MAP_EXISTING.equals(decision.decisionType())) {
                mapExisting(run, step, readJson(decision.connectionOperationJson()));
            } else if (ImportDecision.PLANNED.equals(decision.decisionType())) {
                planned(run, step);
            } else {
                throw new PipelineRunBadRequestException("Недопустимый тип решения " + decision.decisionType()
                        + ": допустимы map_existing, planned");
            }
        } catch (RuntimeException e) {
            if (run.getRawDataRefId() != null) {
                noticeService.saveNoticeInNewTransaction(run.getRawDataRefId(),
                        notice(run, DECISION_FAILED, "error", step.extUid(),
                                "Не удалось применить решение по части " + decision.partId(),
                                Map.of("part_id", decision.partId(), "decision_type", decision.decisionType(),
                                        "reason", String.valueOf(e.getMessage()))));
            }
            throw e;
        }
    }

    private void requireFreshContext(StepRow step, JsonNode target) {
        Long stepVersionId = target.hasNonNull("stepVersionId") ? target.get("stepVersionId").asLong() : null;
        if (stepVersionId == null) {
            throw new PipelineRunBadRequestException("Поле target.stepVersionId обязательно: partId=" + step.extUid());
        }
        if (!stepVersionId.equals(step.id())) {
            throw new PipelineRunConflictException("Контекст паузы устарел: partId=" + step.extUid()
                    + " target.stepVersionId=" + stepVersionId + ", актуальный шаг " + step.id());
        }
        String type = text(target, "type");
        String name = text(target, "name");
        if ((type != null && !type.equalsIgnoreCase(step.operationType()))
                || (name != null && !name.equals(step.operationName()))) {
            throw new PipelineRunConflictException("Контекст паузы устарел: шаг " + step.extUid() + " сохранён как "
                    + step.operationType() + " " + step.operationName() + ", в решении " + type + " " + name);
        }
    }

    private void mapExisting(PipelineRun run, StepRow step, JsonNode connection) {
        if (!connection.hasNonNull("id")) {
            throw new PipelineRunBadRequestException("Для map_existing требуется connectionOperation.id: partId="
                    + step.extUid());
        }
        if (step.calleeOperationVersionId() == null) {
            throw new PipelineRunConflictException("У шага " + step.extUid() + " нет сохранённой операции — "
                    + "сопоставление невозможно, доступно решение planned");
        }
        int connectionOperationId = connection.get("id").asInt();
        OperationVersion operationVersion = operationVersionRepository.findById(step.calleeOperationVersionId())
                .orElseThrow(() -> new PipelineRunNotFoundException(
                        "Версия операции не найдена: id=" + step.calleeOperationVersionId()));

        operationVersion.setConnectionOperationId(connectionOperationId);
        operationVersion.setJsonData(withMatchedOperation(operationVersion.getJsonData(), connection));
        operationVersionRepository.save(operationVersion);

        canonicalRepository.updateStepDecision(step.id(), CALL_STATUS_ARCHITECT_SPECIFIED,
                jsonData(Map.of("connection_operation_id", connectionOperationId)));

        saveNotice(run, DECISION_MAP_EXISTING, "info", step.extUid(),
                "Шаг сопоставлен с архитектурной операцией",
                Map.of("part_id", step.extUid(), "operation_version_id", step.calleeOperationVersionId(),
                        "connection_operation_id", connectionOperationId));
        log.info("Решение map_existing применено: runId={} partId={} operationVersionId={} connectionOperationId={}",
                run.getId(), step.extUid(), step.calleeOperationVersionId(), connectionOperationId);
    }

    private void planned(PipelineRun run, StepRow step) {
        canonicalRepository.updateStepDecision(step.id(), CALL_STATUS_PLANNED, "{}");
        saveNotice(run, DECISION_PLANNED, "info", step.extUid(),
                "Шаг помечен как плановый — архитектурной операции нет",
                Map.of("part_id", step.extUid()));
        log.info("Решение planned применено: runId={} partId={}", run.getId(), step.extUid());
    }

    private String withMatchedOperation(String jsonData, JsonNode connection) {
        try {
            ObjectNode node = jsonData == null || jsonData.isBlank()
                    ? objectMapper.createObjectNode() : (ObjectNode) objectMapper.readTree(jsonData);
            ObjectNode matched = objectMapper.createObjectNode();
            matched.put("operationId", connection.path("id").asInt());
            putIfPresent(matched, "type", text(connection, "operationType"));
            putIfPresent(matched, "name", text(connection, "operationName"));
            putIfPresent(matched, "interfaceCode", text(connection, "interfaceCode"));
            putIfPresent(matched, "containerCode", text(connection, "containerCode"));
            putIfPresent(matched, "productAlias", text(connection, "productAlias"));
            matched.put("source", "architect_decision");
            node.set("matched_operation", matched);
            return objectMapper.writeValueAsString(node);
        } catch (Exception e) {
            throw new IllegalStateException("Не удалось записать matched_operation", e);
        }
    }

    private void saveNotice(PipelineRun run, String code, String level, String entityUid, String message,
                            Map<String, Object> details) {
        if (run.getRawDataRefId() == null) {
            return;
        }
        noticeService.saveNotices(run.getRawDataRefId(),
                List.of(notice(run, code, level, entityUid, message, details)));
    }

    private ArtifactNotice notice(PipelineRun run, String code, String level, String entityUid, String message,
                                  Map<String, Object> details) {
        return new ArtifactNotice(null, null, code, level, "match", run.getRawDataRefId(), "usecase_step",
                entityUid, null, message, jsonData(details), null, null, run.getArtifactUid(), null);
    }

    private String jsonData(Map<String, Object> attributes) {
        Map<String, Object> present = new LinkedHashMap<>();
        attributes.forEach((key, value) -> {
            if (value != null) {
                present.put(key, value);
            }
        });
        String json = JsonDataValidator.toJsonData(present);
        JsonDataValidator.validate(json);
        return json == null ? "{}" : json;
    }

    private JsonNode readJson(String json) {
        try {
            return json == null || json.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException("Не читается JSON: " + json, e);
        }
    }

    private static void putIfPresent(ObjectNode node, String field, String value) {
        if (value != null) {
            node.put(field, value);
        }
    }

    private static String text(JsonNode node, String field) {
        return node != null && node.hasNonNull(field) && !node.get(field).asText().isBlank()
                ? node.get(field).asText() : null;
    }

    private static String textOr(JsonNode node, String field, String fallback) {
        String value = text(node, field);
        return value != null ? value : fallback;
    }
}
