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
import ru.beeline.staging.client.ProductServiceClient;
import ru.beeline.staging.domain.ArtifactBatch;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.canonical.ContainerVersion;
import ru.beeline.staging.domain.canonical.InterfaceVersion;
import ru.beeline.staging.domain.canonical.OperationVersion;
import ru.beeline.staging.domain.canonical.ProductVersion;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.dto.pipelinerun.UseCaseMappingRequest;
import ru.beeline.staging.dto.usecase.UseCaseDraft;
import ru.beeline.staging.exception.PipelineRunBadRequestException;
import ru.beeline.staging.exception.PipelineRunConflictException;
import ru.beeline.staging.exception.PipelineRunNotFoundException;
import ru.beeline.staging.pipeline.saver.ContainerMatchService;
import ru.beeline.staging.pipeline.saver.InterfaceMatchService;
import ru.beeline.staging.pipeline.saver.OperationMatchService;
import ru.beeline.staging.pipeline.saver.ProductMatchService;
import ru.beeline.staging.pipeline.transformer.PlantUmlE2eDecomposer;
import ru.beeline.staging.product.dto.ProductAliasSummary;
import ru.beeline.staging.repository.ArtifactBatchRepository;
import ru.beeline.staging.repository.ImportDecisionRepository;
import ru.beeline.staging.repository.UseCaseCanonicalRepository;
import ru.beeline.staging.repository.UseCaseCanonicalRepository.StepRow;
import ru.beeline.staging.repository.UseCaseCanonicalRepository.UseCaseVersionRow;
import ru.beeline.staging.repository.canonical.OperationVersionRepository;
import ru.beeline.staging.service.ArtifactNoticeService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Slf4j
@Component
@RequiredArgsConstructor
public class UseCaseMappingService {

    public static final String DECISION_PRODUCT = "product";
    public static final String PARTICIPANT_PREFIX = "participant:";

    private static final String NOTICE_MAP_EXISTING = "usecase.saver.decision.map_existing";
    private static final String NOTICE_PLANNED = "usecase.saver.decision.planned";
    private static final String NOTICE_PRODUCT = "usecase.saver.decision.product";
    private static final String NOTICE_EXISTS_UNSPECIFIED = "usecase.saver.decision.exists_unspecified";
    private static final String NOTICE_DEVELOP = "usecase.saver.decision.develop";
    private static final String NOTICE_NOT_A_CALL = "usecase.saver.decision.not_a_call";
    private static final String CALL_STATUS_EXISTS_UNSPECIFIED = "exists_unspecified";
    private static final String CALL_STATUS_NOT_A_CALL = "not_a_call";
    private static final String STEP_REQUIREMENTS = "requirements";
    private static final String STEP_INTERFACE_NAME = "interface_name";
    private static final String STEP_PROTOCOL = "protocol";
    private static final String SOURCE_ARCHITECT = "architect_decision";
    private static final String MATCHED_OPERATION = "matched_operation";
    private static final String DEFAULT_PROTOCOL = "UNKNOWN";
    private static final String SUGGESTION_MAP_OR_PLAN = "map_existing | planned";

    private final UseCaseCanonicalRepository canonicalRepository;
    private final OperationVersionRepository operationVersionRepository;
    private final ImportDecisionRepository   importDecisionRepository;
    private final ArtifactNoticeService      noticeService;
    private final ProductServiceClient       productServiceClient;
    private final ProductMatchService        productMatchService;
    private final ContainerMatchService      containerMatchService;
    private final InterfaceMatchService      interfaceMatchService;
    private final OperationMatchService      operationMatchService;
    private final ArtifactBatchRepository    artifactBatchRepository;
    private final ObjectMapper               objectMapper;

    @Transactional
    public void apply(PipelineRun run, UseCaseMappingRequest request) {
        UseCaseDraft draft = draftOf(run);
        UseCaseVersionRow version = canonicalRepository.findVersionByRunId(run.getId())
                .orElseThrow(() -> noReviewContext(run));
        List<StepRow> steps = canonicalRepository.findSteps(version.id());

        switch (request.getType()) {
            case UseCaseMappingRequest.MAP_EXISTING ->
                    mapExisting(run, operationOf(run, draft, request.getOperationId()), steps,
                            request.getConnectionOperation());
            case UseCaseMappingRequest.PLANNED -> planned(run, operationOf(run, draft, request.getOperationId()), steps);
            case UseCaseMappingRequest.PRODUCT ->
                    product(run, version, draft, steps, request.getParticipant(), request.getProductAlias());
            case UseCaseMappingRequest.EXISTS_UNSPECIFIED -> unlinkedDecision(run,
                    operationOf(run, draft, request.getOperationId()), steps, CALL_STATUS_EXISTS_UNSPECIFIED,
                    UseCaseMappingRequest.EXISTS_UNSPECIFIED, NOTICE_EXISTS_UNSPECIFIED,
                    "Операция существует, в спецификации архитектуры отсутствует");
            case UseCaseMappingRequest.NOT_A_CALL -> unlinkedDecision(run,
                    operationOf(run, draft, request.getOperationId()), steps, CALL_STATUS_NOT_A_CALL,
                    UseCaseMappingRequest.NOT_A_CALL, NOTICE_NOT_A_CALL, "Шаг не является вызовом");
            case UseCaseMappingRequest.DEVELOP ->
                    develop(run, version, operationOf(run, draft, request.getOperationId()), steps, request);
            default -> throw new PipelineRunBadRequestException("Недопустимый тип решения " + request.getType()
                    + ": допустимы map_existing, planned, product, exists_unspecified, develop, not_a_call");
        }
    }

    private void unlinkedDecision(PipelineRun run, UseCaseDraft.Operation operation, List<StepRow> steps,
                                  String callStatus, String decisionType, String noticeCode, String message) {
        List<StepRow> rows = stepsOf(operation, steps);
        Long operationVersionId = operationVersionIdOf(rows);
        if (operationVersionId != null) {
            operationVersionRepository.findById(operationVersionId).ifPresent(this::clearLink);
        }
        rows.forEach(row -> canonicalRepository.updateStepDecision(row.id(), callStatus, "{}"));

        importDecisionRepository.upsert(run.getId(), operation.operationId(), decisionType, null, null);
        saveNotice(run, noticeCode, "usecase_operation", operation.operationId(), message,
                Map.of("operation_id", operation.operationId(), "part_ids", operation.partIds()));
        log.info("usecase-mappings {}: runId={} operationId={}", decisionType, run.getId(), operation.operationId());
    }

    private void develop(PipelineRun run, UseCaseVersionRow usecaseVersion, UseCaseDraft.Operation operation,
                         List<StepRow> steps, UseCaseMappingRequest request) {
        ProductAliasSummary product = productOf(request.getProductAlias());
        String protocol = request.getProtocol() == null || request.getProtocol().isBlank()
                ? DEFAULT_PROTOCOL : request.getProtocol().trim();
        String interfaceCode = interfaceCodeOf(request, operation);
        String interfaceName = request.getInterfaceName() == null || request.getInterfaceName().isBlank()
                ? interfaceCode : request.getInterfaceName().trim();

        OperationVersion operationVersion = operationVersionOf(run, usecaseVersion.branchName(), product,
                interfaceCode, interfaceName, protocol, operation);
        List<StepRow> rows = stepsOf(operation, steps);
        rows.forEach(row -> canonicalRepository.updateStepOperation(row.id(), operationVersion.getId(), "{}"));

        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put(STEP_REQUIREMENTS, request.getRequirements().trim());
        patch.put(STEP_INTERFACE_NAME, interfaceName);
        patch.put(STEP_PROTOCOL, protocol);
        String stepPatch = json(patch);
        rows.forEach(row -> canonicalRepository.updateStepDecision(row.id(),
                UseCaseManualOperations.CALL_STATUS_PLANNED, stepPatch));

        Map<String, Object> target = new LinkedHashMap<>();
        target.put("productAlias", product.getAlias());
        target.put("interfaceCode", interfaceCode);
        target.put("interfaceName", interfaceName);
        target.put("protocol", protocol);
        target.put("requirements", request.getRequirements().trim());
        importDecisionRepository.upsert(run.getId(), operation.operationId(), UseCaseMappingRequest.DEVELOP,
                json(target), null);
        saveNotice(run, NOTICE_DEVELOP, "usecase_operation", operation.operationId(),
                "Операция будет разработана в результате проекта",
                Map.of("operation_id", operation.operationId(), "part_ids", operation.partIds(),
                        "product_alias", product.getAlias(), "interface_code", interfaceCode));
        log.info("usecase-mappings develop: runId={} operationId={} productAlias={} interfaceCode={}",
                run.getId(), operation.operationId(), product.getAlias(), interfaceCode);
    }

    private static String interfaceCodeOf(UseCaseMappingRequest request, UseCaseDraft.Operation operation) {
        if (request.getInterfaceCode() != null && !request.getInterfaceCode().isBlank()) {
            return request.getInterfaceCode().trim();
        }
        if (operation.interfaceCode() != null && !operation.interfaceCode().isBlank()) {
            return operation.interfaceCode();
        }
        return PlantUmlE2eDecomposer.interfaceCode(operation.type(), operation.path());
    }

    private OperationVersion operationVersionOf(PipelineRun run, String branch, ProductAliasSummary product,
                                                String interfaceCode, String interfaceName, String protocol,
                                                UseCaseDraft.Operation operation) {
        String alias = product.getAlias();
        Long rawDataRefId = run.getRawDataRefId();
        Long batchId = batchIdOf(run);

        ProductVersion productVersion = productMatchService.matchOrCreate(alias, alias, product.getName(), null, null,
                null, rawDataRefId, batchId, branch);
        ContainerVersion containerVersion = containerMatchService.matchOrCreate(alias, alias, alias, null, null, null,
                productVersion.getId(), null, rawDataRefId, batchId, branch);
        InterfaceVersion interfaceVersion = interfaceMatchService.matchOrCreate(interfaceCode, interfaceCode,
                protocol, interfaceName, null, null, null, null, containerVersion.getId(), null, rawDataRefId,
                batchId, branch);
        String extUid = PlantUmlE2eDecomposer.operationUid(alias, interfaceCode, operation.type(), operation.path());
        return operationMatchService.matchOrCreate(extUid, extUid, operation.path(), operation.type(), null, null,
                null, null, null, null, interfaceVersion, null, rawDataRefId, batchId, branch, null, null, null);
    }

    private ProductAliasSummary productOf(String productAlias) {
        return productServiceClient.getByAliases(List.of(productAlias)).stream()
                .filter(candidate -> productAlias.equalsIgnoreCase(candidate.getAlias()))
                .findFirst()
                .orElseThrow(() -> new PipelineRunBadRequestException(
                        "Продукт " + productAlias + " не найден в fdm-products"));
    }

    private Long batchIdOf(PipelineRun run) {
        return artifactBatchRepository.findTopByArtifactUidAndArtifactTypeAndRawDataRefIdOrderByCreatedAtDesc(
                run.getArtifactUid(), run.getArtifactType(), run.getRawDataRefId()).map(ArtifactBatch::getId)
                .orElse(null);
    }

    private void mapExisting(PipelineRun run, UseCaseDraft.Operation operation, List<StepRow> steps,
                             UseCaseMappingRequest.ConnectionOperation chosen) {
        List<StepRow> rows = stepsOf(operation, steps);
        Long operationVersionId = operationVersionIdOf(rows);
        if (operationVersionId == null) {
            throw new PipelineRunBadRequestException("У участника " + operation.toAlias()
                    + " не определён продукт — сначала выберите продукт (type=product) или отметьте операцию "
                    + operation.operationId() + " как planned");
        }
        OperationVersion version = operationVersionRepository.findById(operationVersionId)
                .orElseThrow(() -> new PipelineRunNotFoundException(
                        "Версия операции не найдена: id=" + operationVersionId));

        version.setConnectionOperationId(chosen.getId());
        version.setConnectionInterfaceId(chosen.getInterfaceId());
        version.setJsonData(withMatchedOperation(version.getJsonData(), chosen));
        operationVersionRepository.save(version);

        String stepPatch = json(Map.of("connection_operation_id", chosen.getId()));
        rows.forEach(row -> canonicalRepository.updateStepDecision(row.id(),
                UseCaseManualOperations.CALL_STATUS_ARCHITECT_SPECIFIED, stepPatch));

        importDecisionRepository.upsert(run.getId(), operation.operationId(), UseCaseMappingRequest.MAP_EXISTING,
                null, json(connectionOf(chosen)));
        saveNotice(run, NOTICE_MAP_EXISTING, "usecase_operation", operation.operationId(),
                "Операция сопоставлена архитектором с операцией fdm-products",
                Map.of("operation_id", operation.operationId(), "part_ids", operation.partIds(),
                        "operation_version_id", operationVersionId, "connection_operation_id", chosen.getId()));
        log.info("usecase-mappings map_existing: runId={} operationId={} operationVersionId={} connectionOperationId={}",
                run.getId(), operation.operationId(), operationVersionId, chosen.getId());
    }

    private void planned(PipelineRun run, UseCaseDraft.Operation operation, List<StepRow> steps) {
        List<StepRow> rows = stepsOf(operation, steps);
        Long operationVersionId = operationVersionIdOf(rows);
        if (operationVersionId != null) {
            operationVersionRepository.findById(operationVersionId).ifPresent(this::clearLink);
        }
        rows.forEach(row -> canonicalRepository.updateStepDecision(row.id(),
                UseCaseManualOperations.CALL_STATUS_PLANNED, "{}"));

        importDecisionRepository.upsert(run.getId(), operation.operationId(), UseCaseMappingRequest.PLANNED,
                null, null);
        saveNotice(run, NOTICE_PLANNED, "usecase_operation", operation.operationId(),
                "Операция помечена как плановая — архитектурной операции нет",
                Map.of("operation_id", operation.operationId(), "part_ids", operation.partIds()));
        log.info("usecase-mappings planned: runId={} operationId={}", run.getId(), operation.operationId());
    }

    private void product(PipelineRun run, UseCaseVersionRow usecaseVersion, UseCaseDraft draft, List<StepRow> steps,
                         String participantAlias, String productAlias) {
        UseCaseDraft.Participant participant = draft.participants().stream()
                .filter(candidate -> candidate.alias().equals(participantAlias))
                .findFirst()
                .orElseThrow(() -> new PipelineRunNotFoundException("Участник не найден в запуске: runId="
                        + run.getId() + " participant=" + participantAlias));
        ProductAliasSummary product = productOf(productAlias);

        List<UseCaseDraft.Operation> operations = draft.operations().stream()
                .filter(operation -> participant.alias().equals(operation.toAlias()))
                .toList();
        if (!operations.isEmpty()) {
            linkOperationsToProduct(run, usecaseVersion.branchName(), product, operations, steps);
        }

        Map<String, Object> target = new LinkedHashMap<>();
        target.put("productAlias", product.getAlias());
        target.put("productName", product.getName());
        importDecisionRepository.upsert(run.getId(), PARTICIPANT_PREFIX + participant.alias(), DECISION_PRODUCT,
                json(target), null);
        saveNotice(run, NOTICE_PRODUCT, "usecase_participant", participant.alias(),
                "Участнику указан продукт", Map.of("participant", participant.alias(),
                        "product_alias", product.getAlias(), "operations", operations.size()));
        log.info("usecase-mappings product: runId={} participant={} productAlias={} operations={}",
                run.getId(), participant.alias(), product.getAlias(), operations.size());
    }

    private void linkOperationsToProduct(PipelineRun run, String branch, ProductAliasSummary product,
                                         List<UseCaseDraft.Operation> operations, List<StepRow> steps) {
        String alias = product.getAlias();
        Long rawDataRefId = run.getRawDataRefId();
        Long batchId = batchIdOf(run);

        ProductVersion productVersion = productMatchService.matchOrCreate(alias, alias, product.getName(), null, null,
                null, rawDataRefId, batchId, branch);
        ContainerVersion containerVersion = containerMatchService.matchOrCreate(alias, alias, alias, null, null, null,
                productVersion.getId(), null, rawDataRefId, batchId, branch);

        for (UseCaseDraft.Operation operation : operations) {
            String interfaceCode = PlantUmlE2eDecomposer.interfaceCode(operation.type(), operation.path());
            InterfaceVersion interfaceVersion = interfaceMatchService.matchOrCreate(interfaceCode, interfaceCode,
                    DEFAULT_PROTOCOL, operation.type() + " " + operation.path(), null, null, null, null,
                    containerVersion.getId(), null, rawDataRefId, batchId, branch);
            String extUid = PlantUmlE2eDecomposer.operationUid(alias, interfaceCode, operation.type(), operation.path());
            OperationVersion operationVersion = operationMatchService.matchOrCreate(extUid, extUid, operation.path(),
                    operation.type(), null, null, null, null, null, null, interfaceVersion, null, rawDataRefId,
                    batchId, branch, null, null, null);

            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("reason", "Операция " + operation.type() + " " + operation.path()
                    + " не сопоставлена с архитектурой продукта " + alias + " — выберите операцию или отметьте planned");
            patch.put("suggestion", SUGGESTION_MAP_OR_PLAN);
            patch.put("product_alias", alias);
            patch.put("container_code", alias);
            patch.put("interface_code", interfaceCode);
            String stepPatch = json(patch);
            stepsOf(operation, steps).forEach(row ->
                    canonicalRepository.updateStepOperation(row.id(), operationVersion.getId(), stepPatch));
        }
    }

    private void clearLink(OperationVersion version) {
        ObjectNode attributes = readObject(version.getJsonData());
        boolean linked = version.getConnectionOperationId() != null || version.getConnectionInterfaceId() != null
                || attributes.has(MATCHED_OPERATION);
        if (!linked) {
            return;
        }
        version.setConnectionOperationId(null);
        version.setConnectionInterfaceId(null);
        attributes.remove(MATCHED_OPERATION);
        version.setJsonData(write(attributes));
        operationVersionRepository.save(version);
    }

    private String withMatchedOperation(String jsonData, UseCaseMappingRequest.ConnectionOperation chosen) {
        ObjectNode attributes = readObject(jsonData);
        Map<String, Object> matched = new LinkedHashMap<>();
        matched.put("operationId", chosen.getId());
        matched.put("name", chosen.getOperationName());
        matched.put("type", chosen.getOperationType());
        matched.put("interfaceId", chosen.getInterfaceId());
        matched.put("interfaceCode", chosen.getInterfaceCode());
        matched.put("containerCode", chosen.getContainerCode());
        matched.put("productAlias", chosen.getProductAlias());
        matched.put("source", SOURCE_ARCHITECT);
        attributes.set(MATCHED_OPERATION, objectMapper.valueToTree(withoutNulls(matched)));
        return write(attributes);
    }

    private static Map<String, Object> connectionOf(UseCaseMappingRequest.ConnectionOperation chosen) {
        Map<String, Object> connection = new LinkedHashMap<>();
        connection.put("id", chosen.getId());
        connection.put("interfaceId", chosen.getInterfaceId());
        connection.put("operationType", chosen.getOperationType());
        connection.put("operationName", chosen.getOperationName());
        connection.put("interfaceCode", chosen.getInterfaceCode());
        connection.put("containerCode", chosen.getContainerCode());
        connection.put("productAlias", chosen.getProductAlias());
        return connection;
    }

    private UseCaseDraft draftOf(PipelineRun run) {
        if (run.getDraftJson() == null || run.getDraftJson().isBlank()) {
            throw noReviewContext(run);
        }
        try {
            return objectMapper.readValue(run.getDraftJson(), UseCaseDraft.class);
        } catch (Exception e) {
            log.warn("draft_json запуска {} не читается как контекст сверки UseCase", run.getId(), e);
            throw noReviewContext(run);
        }
    }

    private static PipelineRunConflictException noReviewContext(PipelineRun run) {
        return new PipelineRunConflictException("У запуска нет контекста сверки: runId=" + run.getId()
                + " — перезапустите импорт");
    }

    private static UseCaseDraft.Operation operationOf(PipelineRun run, UseCaseDraft draft, String operationId) {
        return draft.operations().stream()
                .filter(operation -> operation.operationId().equals(operationId))
                .findFirst()
                .orElseThrow(() -> new PipelineRunNotFoundException("Операция не найдена в запуске: runId="
                        + run.getId() + " operationId=" + operationId));
    }

    private static List<StepRow> stepsOf(UseCaseDraft.Operation operation, List<StepRow> steps) {
        return steps.stream().filter(step -> operation.partIds().contains(step.extUid())).toList();
    }

    private static Long operationVersionIdOf(List<StepRow> rows) {
        return rows.stream().map(StepRow::calleeOperationVersionId).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private void saveNotice(PipelineRun run, String code, String entityType, String entityUid, String message,
                            Map<String, Object> details) {
        if (run.getRawDataRefId() == null) {
            return;
        }
        noticeService.saveNotices(run.getRawDataRefId(), List.of(new ArtifactNotice(null, null, code, "info",
                "match", run.getRawDataRefId(), entityType, entityUid, null, message, json(details), null, null,
                run.getArtifactUid(), null)));
    }

    private ObjectNode readObject(String json) {
        try {
            JsonNode node = json == null || json.isBlank() ? null : objectMapper.readTree(json);
            return node instanceof ObjectNode object ? object : objectMapper.createObjectNode();
        } catch (Exception e) {
            throw new IllegalStateException("Не читается json_data версии операции: " + json, e);
        }
    }

    private String json(Map<String, Object> values) {
        return write(withoutNulls(values));
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Не удалось сериализовать json", e);
        }
    }

    private static Map<String, Object> withoutNulls(Map<String, Object> values) {
        Map<String, Object> present = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            if (value != null) {
                present.put(key, value);
            }
        });
        return present;
    }
}
