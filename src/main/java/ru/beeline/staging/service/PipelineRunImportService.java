/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.beeline.staging.client.DocumentServiceClient;
import ru.beeline.staging.client.SourceMetricClient;
import ru.beeline.staging.domain.Configuration;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.SourceSystem;
import ru.beeline.staging.dto.pipelinerun.CreatePipelineRunRequest;
import ru.beeline.staging.dto.pipelinerun.CreatePipelineRunResponse;
import ru.beeline.staging.exception.ActivePipelineRunException;
import ru.beeline.staging.exception.DocumentNotFoundException;
import ru.beeline.staging.exception.ManualRunLimitExceededException;
import ru.beeline.staging.exception.PipelineRunBadRequestException;
import ru.beeline.staging.exception.PipelineRunNotFoundException;
import ru.beeline.staging.product.dto.ContainerMetricDto;
import ru.beeline.staging.product.dto.InterfaceMetricDto;
import ru.beeline.staging.product.dto.ProductMetricDto;
import ru.beeline.staging.product.dto.SourceMetricDto;
import ru.beeline.staging.repository.ConfigurationRepository;
import ru.beeline.staging.repository.DataTypeRepository;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.SourceSystemRepository;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class PipelineRunImportService {

    public static final String USECASE_TYPE = "usecase";
    public static final String E2E_PLANTUML_TYPE = "e2e-plantuml";
    public static final String STRUCTURIZR_SEQUENCE_TYPE = "structurizr-sequence";
    public static final String STRUCTURIZR_ARCHITECTURE_TYPE = "structurizr-architecture";
    public static final String METRIC_QUERIES_TYPE = "metric-queries";

    private static final String MANUAL_SOURCE_SYSTEM = "beeatlas-ui";
    private static final Set<String> METRIC_ENTITY_TYPES = Set.of("product", "container", "interface");

    private static final int MAX_BRANCH_LENGTH = 64;
    private static final int MAX_PLANT_UML_BYTES = 512 * 1024;
    private static final String MANUAL_SOURCE = "manual";
    private static final String INITIAL_STATUS = "pending";
    private static final String CANCELLED_STATUS = "cancelled";
    private static final List<String> TERMINAL_STATUSES = List.of("completed", "failed", CANCELLED_STATUS,
            "completed_without_publish");

    private static final Map<String, String> SOURCE_SYSTEM_BY_SOURCE = Map.of(
            MANUAL_SOURCE, "beeatlas-ui",
            "solution-checker", "solution-checker",
            "confluence", "confluence");

    private static final String ACTIVE_ARTIFACT_UNIQUE_INDEX = "idx_pipeline_runs_one_active_per_artifact";

    private final PipelineRunRepository pipelineRunRepository;
    private final DataTypeRepository dataTypeRepository;
    private final SourceSystemRepository sourceSystemRepository;
    private final ConfigurationRepository configurationRepository;
    private final DocumentServiceClient documentServiceClient;
    private final PipelineExecutionService pipelineExecutionService;
    private final SourceMetricClient sourceMetricClient;
    private final PlatformTransactionManager stagingTransactionManager;

    @Value("${staging.manual-run.max-active-per-user:3}")
    private int maxActiveManualRunsPerUser;

    public CreatePipelineRunResponse createImportRun(CreatePipelineRunRequest request, Integer createdByUserId) {
        String artifactType = required(request.getArtifactType(), "artifactType");
        String artifactUid = required(request.getArtifactUid(), "artifactUid");
        try {
            return new TransactionTemplate(stagingTransactionManager)
                    .execute(status -> createImportRunInTransaction(request, createdByUserId, artifactType, artifactUid));
        } catch (DataIntegrityViolationException e) {
            if (!isActiveArtifactUniqueViolation(e)) {
                throw e;
            }
            throw activeRunConflict(artifactUid, artifactType);
        }
    }

    private CreatePipelineRunResponse createImportRunInTransaction(CreatePipelineRunRequest request,
                                                                    Integer createdByUserId,
                                                                    String artifactType,
                                                                    String artifactUid) {
        String source = required(request.getSource(), "source");
        JsonNode payload = request.getPayload();
        if (payload == null || !payload.isObject()) {
            throw new PipelineRunBadRequestException("Поле payload обязательно и должно быть объектом");
        }
        String branch = resolveBranch(request.getBranch());

        dataTypeRepository.findByCode(artifactType)
                .orElseThrow(() -> new PipelineRunNotFoundException(
                        "Тип артефакта не зарегистрирован в data_types: " + artifactType));
        SourceSystem sourceSystem = resolveSourceSystem(artifactType, source);

        validatePayload(artifactType, payload);

        Long supersededRunId = cancelSupersededRun(request.getSupersedesRunId());
        if (supersededRunId == null) {
            rejectIfActiveRunExists(artifactUid, artifactType);
        }
        if (METRIC_QUERIES_TYPE.equals(artifactType)) {
            rejectIfManualRunLimitExceeded(createdByUserId, sourceSystem);
            payload = resolveMetricQueriesPayload(artifactUid, payload);
        }

        PipelineRun run = new PipelineRun();
        run.setArtifactUid(artifactUid);
        run.setArtifactType(artifactType);
        run.setStatus(INITIAL_STATUS);
        run.setPayload(payload.toString());
        run.setSourceId(sourceSystem.getId());
        run.setBranch(branch);
        run.setSupersedesRunId(supersededRunId);
        run.setConfigurationId(manualConfigurationId(artifactType));
        run.setCreatedByUserId(createdByUserId != null ? createdByUserId : authorOf(supersededRunId));
        run = pipelineRunRepository.saveAndFlush(run);

        log.info("Created manual import run {}: artifactType={} artifactUid={} source={} branch={} supersedes={}",
                run.getId(), artifactType, artifactUid, source, branch, supersededRunId);

        pipelineExecutionService.submitArtifactChain(run.getId(), artifactType, artifactType);

        return new CreatePipelineRunResponse(run.getId(), artifactType, artifactUid, run.getStatus(),
                statusUrl(run.getId(), artifactType));
    }

    private ActivePipelineRunException activeRunConflict(String artifactUid, String artifactType) {
        Long activeRunId = pipelineRunRepository
                .findFirstByArtifactUidAndArtifactTypeAndStatusNotInOrderByStartedAtDesc(
                        artifactUid, artifactType, TERMINAL_STATUSES)
                .map(PipelineRun::getId)
                .orElse(null);
        return new ActivePipelineRunException(
                "Для артефакта уже выполняется запуск: artifactUid=" + artifactUid, activeRunId);
    }

    private static boolean isActiveArtifactUniqueViolation(DataIntegrityViolationException e) {
        Throwable cause = e.getMostSpecificCause();
        String message = cause != null ? cause.getMessage() : e.getMessage();
        return message != null && message.contains(ACTIVE_ARTIFACT_UNIQUE_INDEX);
    }

    private Integer authorOf(Long runId) {
        return runId == null ? null : pipelineRunRepository.findById(runId)
                .map(PipelineRun::getCreatedByUserId)
                .orElse(null);
    }

    private Long manualConfigurationId(String artifactType) {
        Long id = configurationRepository.findByArtifactTypeAndIsActiveTrue(artifactType).stream()
                .filter(configuration -> configuration.getScheduleIntervalSeconds() == null)
                .map(Configuration::getId)
                .findFirst()
                .orElse(null);
        if (id == null) {
            log.warn("No active manual configuration (schedule_interval_seconds IS NULL) for artifactType={}; "
                    + "the run will be created with configuration_id=null", artifactType);
        }
        return id;
    }

    private SourceSystem resolveSourceSystem(String artifactType, String source) {
        if ((E2E_PLANTUML_TYPE.equals(artifactType) || STRUCTURIZR_SEQUENCE_TYPE.equals(artifactType)
                || METRIC_QUERIES_TYPE.equals(artifactType))
                && !MANUAL_SOURCE.equals(source)) {
            throw new PipelineRunBadRequestException(
                    "Для типа " + artifactType + " допустим только source=" + MANUAL_SOURCE);
        }
        String code = SOURCE_SYSTEM_BY_SOURCE.get(source);
        if (code == null) {
            throw new PipelineRunBadRequestException("Неизвестный source: " + source);
        }
        return sourceSystemRepository.findByCode(code)
                .orElseThrow(() -> new PipelineRunNotFoundException(
                        "Источник не зарегистрирован в source_systems: " + code));
    }

    private void validatePayload(String artifactType, JsonNode payload) {
        switch (artifactType) {
            case USECASE_TYPE -> validateUseCasePayload(payload);
            case E2E_PLANTUML_TYPE -> validateE2ePlantUmlPayload(payload);
            case STRUCTURIZR_SEQUENCE_TYPE -> validateStructurizrSequencePayload(payload);
            case STRUCTURIZR_ARCHITECTURE_TYPE -> validateStructurizrArchitecturePayload(payload);
            case METRIC_QUERIES_TYPE -> validateMetricQueriesPayload(payload);
            default -> { }
        }
    }

    private void validateMetricQueriesPayload(JsonNode payload) {
        String entityType = requirePayloadField(payload, "entityType");
        if (!METRIC_ENTITY_TYPES.contains(entityType)) {
            throw new PipelineRunBadRequestException(
                    "Поле payload.entityType должно быть одним из: product, container, interface");
        }
    }

    private void validateStructurizrSequencePayload(JsonNode payload) {
        if (payload.has("plantUml")) {
            throw new PipelineRunBadRequestException(
                    "Для типа " + STRUCTURIZR_SEQUENCE_TYPE + " поле payload.plantUml не принимается: передайте docId");
        }
        JsonNode docId = payload.get("docId");
        if (docId == null || docId.isNull()) {
            throw new PipelineRunBadRequestException("Поле payload.docId обязательно");
        }
        if (!docId.isIntegralNumber() || !docId.canConvertToLong()) {
            throw new PipelineRunBadRequestException("Поле payload.docId должно быть целым числом");
        }
        requireDocumentExists(docId.asLong());
    }

    private void validateUseCasePayload(JsonNode payload) {
        requirePayloadField(payload, "projectCode");
        requirePayloadField(payload, "name");
        String plantUml = requirePayloadField(payload, "plantUml");
        validatePlantUmlSize(plantUml);
    }

    private void validateE2ePlantUmlPayload(JsonNode payload) {
        requirePayloadField(payload, "name");

        String plantUml = text(payload, "plantUml");
        boolean hasPlantUml = plantUml != null && !plantUml.isBlank();
        boolean hasDocId = payload.hasNonNull("docId");
        if (hasPlantUml == hasDocId) {
            throw new PipelineRunBadRequestException(
                    "Требуется ровно одно из полей payload.plantUml и payload.docId");
        }

        if (hasPlantUml) {
            validatePlantUmlSize(plantUml);
            return;
        }
        JsonNode docId = payload.get("docId");
        if (!docId.canConvertToLong()) {
            throw new PipelineRunBadRequestException("Поле payload.docId должно быть числом");
        }
        requireDocumentExists(docId.asLong());
    }

    private void validateStructurizrArchitecturePayload(JsonNode payload) {
        JsonNode docId = payload.get("docId");
        if (docId == null || docId.isNull() || !docId.canConvertToLong()) {
            throw new PipelineRunBadRequestException("Поле payload.docId обязательно и должно быть числом");
        }
        requireDocumentExists(docId.asLong());
    }

    private void requireDocumentExists(long docId) {
        try {
            documentServiceClient.fetchContent(docId);
        } catch (DocumentNotFoundException e) {
            throw new PipelineRunNotFoundException("Документ не найден в document-service: docId=" + docId);
        }
    }

    private void validatePlantUmlSize(String plantUml) {
        if (plantUml.getBytes(StandardCharsets.UTF_8).length > MAX_PLANT_UML_BYTES) {
            throw new PipelineRunBadRequestException(
                    "Размер payload.plantUml превышает " + MAX_PLANT_UML_BYTES + " байт");
        }
    }

    private Long cancelSupersededRun(Long supersedesRunId) {
        if (supersedesRunId == null) {
            return null;
        }
        PipelineRun superseded = pipelineRunRepository.findById(supersedesRunId)
                .orElseThrow(() -> new PipelineRunNotFoundException(
                        "Запуск не найден: supersedesRunId=" + supersedesRunId));
        if (!TERMINAL_STATUSES.contains(superseded.getStatus())) {
            pipelineRunRepository.markCompleted(superseded.getId(), CANCELLED_STATUS);
            log.info("Cancelled run {} superseded by a new import request", superseded.getId());
        }
        return superseded.getId();
    }

    private void rejectIfActiveRunExists(String artifactUid, String artifactType) {
        Optional<PipelineRun> active = pipelineRunRepository
                .findFirstByArtifactUidAndArtifactTypeAndStatusNotInOrderByStartedAtDesc(
                        artifactUid, artifactType, TERMINAL_STATUSES);
        if (active.isPresent()) {
            throw new ActivePipelineRunException(
                    "Для артефакта уже выполняется запуск: artifactUid=" + artifactUid, active.get().getId());
        }
    }

    private void rejectIfManualRunLimitExceeded(Integer authorId, SourceSystem sourceSystem) {
        if (authorId == null) {
            return;
        }
        long active = pipelineRunRepository.countActiveRunsByAuthorAndSource(
                authorId, sourceSystem.getId(), TERMINAL_STATUSES);
        if (active >= maxActiveManualRunsPerUser) {
            throw new ManualRunLimitExceededException(
                    "Превышен лимит одновременных ручных запусков: не более " + maxActiveManualRunsPerUser);
        }
    }

    private JsonNode resolveMetricQueriesPayload(String artifactUid, JsonNode payload) {
        String entityType = text(payload, "entityType");
        MetricSource source = findMetricSource(sourceMetricClient.fetchAll(), artifactUid, entityType);
        if (source == null) {
            throw new PipelineRunNotFoundException(
                    "Сущность не найдена в fdm-products: artifactUid=" + artifactUid + ", entityType=" + entityType);
        }
        ObjectNode resolved = JsonNodeFactory.instance.objectNode();
        resolved.put("entity_type", entityType);
        resolved.put("name", source.name());
        resolved.put("apiMetricTemplateUrl", source.url());
        return resolved;
    }

    private MetricSource findMetricSource(SourceMetricDto response, String uid, String entityType) {
        return switch (entityType) {
            case "product" -> nullSafe(response.getProducts()).stream()
                    .filter(item -> uid.equals(item.getAlias()) && hasText(item.getSourceMetric()))
                    .findFirst()
                    .map(item -> new MetricSource(item.getAlias(), item.getSourceMetric()))
                    .orElse(null);
            case "container" -> nullSafe(response.getContainers()).stream()
                    .filter(item -> uid.equals(item.getCode()) && hasText(item.getSourceMetric()))
                    .findFirst()
                    .map(item -> new MetricSource(item.getCode(), item.getSourceMetric()))
                    .orElse(null);
            case "interface" -> nullSafe(response.getInterfaces()).stream()
                    .filter(item -> uid.equals(item.getCode()) && hasText(item.getSourceMetric()))
                    .findFirst()
                    .map(item -> new MetricSource(item.getCode(), item.getSourceMetric()))
                    .orElse(null);
            case "discovered-interface" -> nullSafe(response.getDiscoveredInterfaces()).stream()
                    .filter(item -> uid.equals(trimToNull(item.getExternalId())) && hasText(item.getSourceMetric()))
                    .findFirst()
                    .map(item -> new MetricSource(discoveredName(item.getName(), uid), item.getSourceMetric()))
                    .orElse(null);
            default -> null;
        };
    }

    private static <T> List<T> nullSafe(List<T> list) {
        return list != null ? list : List.of();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String discoveredName(String name, String uid) {
        String trimmed = trimToNull(name);
        return trimmed != null ? trimmed : uid;
    }

    private record MetricSource(String name, String url) { }

    private String resolveBranch(String branch) {
        if (branch == null || branch.isBlank()) {
            return RunBranchResolver.DEFAULT_BRANCH;
        }
        String trimmed = branch.trim();
        if (trimmed.length() > MAX_BRANCH_LENGTH) {
            throw new PipelineRunBadRequestException("Поле branch длиннее " + MAX_BRANCH_LENGTH + " символов");
        }
        return trimmed;
    }

    private String statusUrl(Long runId, String artifactType) {
        String url = "/api/v1/pipeline-runs/" + runId + "/status";
        return USECASE_TYPE.equals(artifactType) ? url + "?waitFor=awaiting_review&timeoutMs=30000" : url;
    }

    private String requirePayloadField(JsonNode payload, String field) {
        String value = text(payload, field);
        if (value == null || value.isBlank()) {
            throw new PipelineRunBadRequestException("Поле payload." + field + " обязательно");
        }
        return value;
    }

    private String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new PipelineRunBadRequestException("Поле " + field + " обязательно");
        }
        return value.trim();
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
