package ru.beeline.staging.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import ru.beeline.staging.client.DocumentServiceClient;
import ru.beeline.staging.client.SourceMetricClient;
import ru.beeline.staging.domain.Configuration;
import ru.beeline.staging.domain.DataType;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.SourceSystem;
import ru.beeline.staging.dto.pipelinerun.CreatePipelineRunRequest;
import ru.beeline.staging.dto.pipelinerun.CreatePipelineRunResponse;
import ru.beeline.staging.exception.ActivePipelineRunException;
import ru.beeline.staging.exception.DocumentNotFoundException;
import ru.beeline.staging.exception.ManualRunLimitExceededException;
import ru.beeline.staging.exception.PipelineRunBadRequestException;
import ru.beeline.staging.exception.PipelineRunNotFoundException;
import ru.beeline.staging.product.dto.ProductMetricDto;
import ru.beeline.staging.product.dto.SourceMetricDto;
import ru.beeline.staging.repository.ConfigurationRepository;
import ru.beeline.staging.repository.DataTypeRepository;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.SourceSystemRepository;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PipelineRunImportServiceTest {

    private static final String E2E_PLANTUML = "e2e-plantuml";
    private static final String UID = "E2E-001";

    private final ObjectMapper objectMapper = new ObjectMapper();

    private PipelineRunRepository pipelineRunRepository;
    private DataTypeRepository dataTypeRepository;
    private SourceSystemRepository sourceSystemRepository;
    private ConfigurationRepository configurationRepository;
    private DocumentServiceClient documentServiceClient;
    private PipelineExecutionService pipelineExecutionService;
    private SourceMetricClient sourceMetricClient;
    private PlatformTransactionManager stagingTransactionManager;
    private PipelineRunImportService service;

    @BeforeEach
    void setUp() {
        pipelineRunRepository = mock(PipelineRunRepository.class);
        dataTypeRepository = mock(DataTypeRepository.class);
        sourceSystemRepository = mock(SourceSystemRepository.class);
        configurationRepository = mock(ConfigurationRepository.class);
        documentServiceClient = mock(DocumentServiceClient.class);
        pipelineExecutionService = mock(PipelineExecutionService.class);
        sourceMetricClient = mock(SourceMetricClient.class);
        stagingTransactionManager = mock(PlatformTransactionManager.class);
        TransactionStatus txStatus = mock(TransactionStatus.class);
        when(stagingTransactionManager.getTransaction(any(TransactionDefinition.class))).thenReturn(txStatus);
        service = new PipelineRunImportService(pipelineRunRepository, dataTypeRepository, sourceSystemRepository,
                configurationRepository, documentServiceClient, pipelineExecutionService, sourceMetricClient,
                stagingTransactionManager);
        ReflectionTestUtils.setField(service, "maxActiveManualRunsPerUser", 3);

        when(configurationRepository.findByArtifactTypeAndIsActiveTrue(anyString()))
                .thenReturn(List.of(manualConfiguration()));
        when(dataTypeRepository.findByCode(anyString())).thenReturn(Optional.of(dataType()));
        when(sourceSystemRepository.findByCode(anyString())).thenReturn(Optional.of(sourceSystem()));
        when(pipelineRunRepository.findFirstByArtifactUidAndArtifactTypeAndStatusNotInOrderByStartedAtDesc(
                anyString(), anyString(), anyList())).thenReturn(Optional.empty());
        when(pipelineRunRepository.saveAndFlush(any(PipelineRun.class))).thenAnswer(invocation -> {
            PipelineRun run = invocation.getArgument(0);
            run.setId(77L);
            return run;
        });
    }

    @Test
    @DisplayName("Запуск по тексту PlantUML создаёт run в ветке main и стартует цепочку")
    void startsChainForPlantUmlPayload() {
        CreatePipelineRunResponse response = service.createImportRun(request("""
                {"name": "Смена тарифа", "plantUml": "@startuml\\nA -> B: GET /x\\n@enduml"}"""), null);

        assertThat(response.runId()).isEqualTo(77L);
        assertThat(response.artifactType()).isEqualTo(E2E_PLANTUML);
        assertThat(response.statusUrl()).isEqualTo("/api/v1/pipeline-runs/77/status");
        verify(pipelineExecutionService).submitArtifactChain(77L, E2E_PLANTUML, E2E_PLANTUML);

        PipelineRun saved = savedRun();
        assertThat(saved.getBranch()).isEqualTo("main");
        assertThat(saved.getSourceId()).isEqualTo(5);
        assertThat(saved.getConfigurationId()).isEqualTo(9L);
        assertThat(saved.getPayload()).contains("Смена тарифа");
    }

    @Test
    @DisplayName("Явная ветка запуска фиксируется в pipeline_runs")
    void keepsExplicitBranch() {
        CreatePipelineRunRequest request = request("""
                {"name": "Смена тарифа", "plantUml": "@startuml\\n@enduml"}""");
        request.setBranch("feature/x");

        service.createImportRun(request, null);

        assertThat(savedRun().getBranch()).isEqualTo("feature/x");
    }

    @Test
    @DisplayName("plantUml и docId одновременно — 400")
    void rejectsBothPlantUmlAndDocId() {
        assertThatThrownBy(() -> service.createImportRun(request("""
                {"name": "N", "plantUml": "@startuml\\n@enduml", "docId": 12}"""), null))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessageContaining("ровно одно");
    }

    @Test
    @DisplayName("Ни plantUml, ни docId — 400")
    void rejectsMissingSource() {
        assertThatThrownBy(() -> service.createImportRun(request("""
                {"name": "N"}"""), null))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessageContaining("ровно одно");
    }

    @Test
    @DisplayName("Пустой name — 400")
    void rejectsMissingName() {
        assertThatThrownBy(() -> service.createImportRun(request("""
                {"name": "  ", "plantUml": "@startuml\\n@enduml"}"""), null))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessageContaining("payload.name");
    }

    @Test
    @DisplayName("plantUml больше 512 КБ — 400")
    void rejectsOversizedPlantUml() {
        String oversized = "@".repeat(512 * 1024 + 1);
        assertThatThrownBy(() -> service.createImportRun(request(
                "{\"name\": \"N\", \"plantUml\": \"" + oversized + "\"}"), null))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessageContaining("превышает");
    }

    @Test
    @DisplayName("Для e2e-plantuml допустим только source=manual")
    void rejectsNonManualSource() {
        CreatePipelineRunRequest request = request("""
                {"name": "N", "plantUml": "@startuml\\n@enduml"}""");
        request.setSource("confluence");

        assertThatThrownBy(() -> service.createImportRun(request, null))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessageContaining("source=manual");
    }

    @Test
    @DisplayName("Ненайденный docId — 404")
    void rejectsUnknownDocId() {
        when(documentServiceClient.fetchContent(42L)).thenThrow(new DocumentNotFoundException(42L));

        assertThatThrownBy(() -> service.createImportRun(request("""
                {"name": "N", "docId": 42}"""), null))
                .isInstanceOf(PipelineRunNotFoundException.class)
                .hasMessageContaining("docId=42");
        verify(pipelineExecutionService, never()).submitArtifactChain(anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("Незарегистрированный тип артефакта — 404")
    void rejectsUnknownArtifactType() {
        when(dataTypeRepository.findByCode(E2E_PLANTUML)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createImportRun(request("""
                {"name": "N", "plantUml": "@startuml\\n@enduml"}"""), null))
                .isInstanceOf(PipelineRunNotFoundException.class)
                .hasMessageContaining("data_types");
    }

    @Test
    @DisplayName("Активный запуск без supersedesRunId — 409 со ссылкой на активный")
    void rejectsSecondActiveRun() {
        PipelineRun active = new PipelineRun();
        active.setId(11L);
        when(pipelineRunRepository.findFirstByArtifactUidAndArtifactTypeAndStatusNotInOrderByStartedAtDesc(
                eq(UID), eq(E2E_PLANTUML), anyList())).thenReturn(Optional.of(active));

        assertThatThrownBy(() -> service.createImportRun(request("""
                {"name": "N", "plantUml": "@startuml\\n@enduml"}"""), null))
                .isInstanceOf(ActivePipelineRunException.class)
                .extracting(e -> ((ActivePipelineRunException) e).getActiveRunId())
                .isEqualTo(11L);
    }

    @Test
    @DisplayName("Гонка двух INSERT по одному артефакту — unique index → 409 с activeRunId победителя")
    void mapsUniqueViolationToActiveRunConflict() {
        PipelineRun winner = new PipelineRun();
        winner.setId(42L);
        when(pipelineRunRepository.findFirstByArtifactUidAndArtifactTypeAndStatusNotInOrderByStartedAtDesc(
                eq(UID), eq(E2E_PLANTUML), anyList()))
                .thenReturn(Optional.empty(), Optional.of(winner));
        when(pipelineRunRepository.saveAndFlush(any(PipelineRun.class))).thenThrow(
                new DataIntegrityViolationException(
                        "duplicate",
                        new RuntimeException(
                                "ERROR: duplicate key value violates unique constraint "
                                        + "\"idx_pipeline_runs_one_active_per_artifact\"")));

        assertThatThrownBy(() -> service.createImportRun(request("""
                {"name": "N", "plantUml": "@startuml\\n@enduml"}"""), null))
                .isInstanceOf(ActivePipelineRunException.class)
                .extracting(e -> ((ActivePipelineRunException) e).getActiveRunId())
                .isEqualTo(42L);
        verify(pipelineExecutionService, never()).submitArtifactChain(anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("supersedesRunId отменяет активный запуск и пропускает новый")
    void cancelsSupersededRun() {
        PipelineRun previous = new PipelineRun();
        previous.setId(11L);
        previous.setStatus("awaiting_review");
        when(pipelineRunRepository.findById(11L)).thenReturn(Optional.of(previous));

        CreatePipelineRunRequest request = request("""
                {"name": "N", "plantUml": "@startuml\\n@enduml"}""");
        request.setSupersedesRunId(11L);

        service.createImportRun(request, null);

        verify(pipelineRunRepository).markCompleted(11L, "cancelled");
        verify(pipelineRunRepository, never())
                .findFirstByArtifactUidAndArtifactTypeAndStatusNotInOrderByStartedAtDesc(
                        anyString(), anyString(), anyList());
        assertThat(savedRun().getSupersedesRunId()).isEqualTo(11L);
    }

    @Test
    @DisplayName("Ненайденный supersedesRunId — 404")
    void rejectsUnknownSupersededRun() {
        when(pipelineRunRepository.findById(99L)).thenReturn(Optional.empty());

        CreatePipelineRunRequest request = request("""
                {"name": "N", "plantUml": "@startuml\\n@enduml"}""");
        request.setSupersedesRunId(99L);

        assertThatThrownBy(() -> service.createImportRun(request, null))
                .isInstanceOf(PipelineRunNotFoundException.class)
                .hasMessageContaining("supersedesRunId=99");
    }

    @Test
    @DisplayName("Для usecase обязателен projectCode")
    void requiresProjectCodeForUseCase() {
        CreatePipelineRunRequest request = request("""
                {"name": "N", "plantUml": "@startuml\\n@enduml"}""");
        request.setArtifactType(PipelineRunImportService.USECASE_TYPE);

        assertThatThrownBy(() -> service.createImportRun(request, null))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessageContaining("payload.projectCode");
    }

    @Test
    @DisplayName("statusUrl для usecase ждёт HITL-гейт")
    void buildsWaitingStatusUrlForUseCase() {
        CreatePipelineRunRequest request = request("""
                {"projectCode": "PRJ-1", "name": "N", "plantUml": "@startuml\\n@enduml"}""");
        request.setArtifactType(PipelineRunImportService.USECASE_TYPE);

        assertThat(service.createImportRun(request, null).statusUrl())
                .isEqualTo("/api/v1/pipeline-runs/77/status?waitFor=awaiting_review&timeoutMs=30000");
    }

    @Test
    @DisplayName("structurizr-sequence: docId существующего документа создаёт один прогон")
    void startsStructurizrRunForExistingDocument() {
        when(documentServiceClient.fetchContent(42L)).thenReturn("{\"model\":{}}");

        CreatePipelineRunResponse response = service.createImportRun(structurizrRequest("{\"docId\": 42}"), null);

        assertThat(response.artifactType()).isEqualTo(PipelineRunImportService.STRUCTURIZR_SEQUENCE_TYPE);
        assertThat(response.artifactUid()).isEqualTo("CHECKOUT");
        verify(pipelineExecutionService).submitArtifactChain(77L, "structurizr-sequence", "structurizr-sequence");
        assertThat(savedRun().getBranch()).isEqualTo("main");
    }

    @Test
    @DisplayName("structurizr-sequence: документа нет в document-service — 404, прогон не создаётся")
    void rejectsStructurizrRunWithoutDocument() {
        when(documentServiceClient.fetchContent(42L)).thenThrow(new DocumentNotFoundException(42L));

        assertThatThrownBy(() -> service.createImportRun(structurizrRequest("{\"docId\": 42}"), null))
                .isInstanceOf(PipelineRunNotFoundException.class)
                .hasMessage("Документ не найден в document-service: docId=42");
        verify(pipelineRunRepository, never()).saveAndFlush(any(PipelineRun.class));
        verify(pipelineExecutionService, never()).submitArtifactChain(anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("structurizr-sequence: без docId, с нечисловым docId или с plantUml — 400, прогон не создаётся")
    void rejectsStructurizrRunWithoutNumericDocId() {
        assertThatThrownBy(() -> service.createImportRun(structurizrRequest("{}"), null))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessageContaining("payload.docId обязательно");
        assertThatThrownBy(() -> service.createImportRun(structurizrRequest("{\"docId\": \"42\"}"), null))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessageContaining("целым числом");
        assertThatThrownBy(() -> service.createImportRun(structurizrRequest("{\"docId\": 4.2}"), null))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessageContaining("целым числом");
        assertThatThrownBy(() -> service.createImportRun(structurizrRequest(
                "{\"docId\": 42, \"plantUml\": \"@startuml\"}"), null))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessageContaining("plantUml");
        verify(pipelineRunRepository, never()).saveAndFlush(any(PipelineRun.class));
        verify(documentServiceClient, never()).fetchContent(anyLong());
    }

    @Test
    @DisplayName("structurizr-sequence: повторный запуск, пока прежний не завершён, — та же ошибка активного прогона")
    void rejectsSecondActiveStructurizrRun() {
        when(documentServiceClient.fetchContent(42L)).thenReturn("{}");
        PipelineRun active = new PipelineRun();
        active.setId(11L);
        when(pipelineRunRepository.findFirstByArtifactUidAndArtifactTypeAndStatusNotInOrderByStartedAtDesc(
                eq("CHECKOUT"), eq("structurizr-sequence"), anyList())).thenReturn(Optional.of(active));

        assertThatThrownBy(() -> service.createImportRun(structurizrRequest("{\"docId\": 42}"), null))
                .isInstanceOf(ActivePipelineRunException.class);
    }

    @Test
    @DisplayName("metric-queries: ссылка разрешается из fdm-products и запускается цепочка без скана")
    void startsMetricQueriesRunWithResolvedSource() {
        when(sourceMetricClient.fetchAll()).thenReturn(metricSource("beeatlas", "https://grafana/d/abc/x"));

        CreatePipelineRunResponse response = service.createImportRun(metricRequest("product"), 42);

        assertThat(response.runId()).isEqualTo(77L);
        assertThat(response.artifactType()).isEqualTo(PipelineRunImportService.METRIC_QUERIES_TYPE);
        verify(pipelineExecutionService).submitArtifactChain(77L,
                PipelineRunImportService.METRIC_QUERIES_TYPE, PipelineRunImportService.METRIC_QUERIES_TYPE);
        assertThat(savedRun().getPayload())
                .contains("\"entity_type\":\"product\"")
                .contains("\"name\":\"beeatlas\"")
                .contains("\"apiMetricTemplateUrl\":\"https://grafana/d/abc/x\"");
    }

    @Test
    @DisplayName("metric-queries: без entityType — 400")
    void rejectsMetricQueriesWithoutEntityType() {
        assertThatThrownBy(() -> service.createImportRun(metricRequest(null), 42))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessageContaining("payload.entityType");
    }

    @Test
    @DisplayName("metric-queries: сущность не найдена в fdm-products — 404")
    void rejectsMetricQueriesWhenSourceNotFound() {
        when(sourceMetricClient.fetchAll()).thenReturn(metricSource("other", "https://grafana/d/abc/x"));

        assertThatThrownBy(() -> service.createImportRun(metricRequest("product"), 42))
                .isInstanceOf(PipelineRunNotFoundException.class)
                .hasMessageContaining("fdm-products");
        verify(pipelineExecutionService, never()).submitArtifactChain(anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("metric-queries: превышен лимит ручных запусков — 429")
    void rejectsMetricQueriesWhenLimitExceeded() {
        when(pipelineRunRepository.countActiveRunsByAuthorAndSource(eq(42), eq(5), anyList())).thenReturn(3L);

        assertThatThrownBy(() -> service.createImportRun(metricRequest("product"), 42))
                .isInstanceOf(ManualRunLimitExceededException.class)
                .hasMessageContaining("лимит");
        verify(sourceMetricClient, never()).fetchAll();
    }

    @Test
    @DisplayName("metric-queries: без автора лимит не проверяется")
    void skipsLimitWithoutAuthor() {
        when(sourceMetricClient.fetchAll()).thenReturn(metricSource("beeatlas", "https://grafana/d/abc/x"));

        service.createImportRun(metricRequest("product"), null);

        verify(pipelineRunRepository, never()).countActiveRunsByAuthorAndSource(any(), any(), anyList());
        verify(pipelineExecutionService).submitArtifactChain(77L,
                PipelineRunImportService.METRIC_QUERIES_TYPE, PipelineRunImportService.METRIC_QUERIES_TYPE);
    }

    @Test
    @DisplayName("metric-queries: допустим только source=manual")
    void rejectsNonManualSourceForMetricQueries() {
        CreatePipelineRunRequest request = metricRequest("product");
        request.setSource("confluence");

        assertThatThrownBy(() -> service.createImportRun(request, 42))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessageContaining("source=manual");
    }

    private CreatePipelineRunRequest metricRequest(String entityType) {
        CreatePipelineRunRequest request = new CreatePipelineRunRequest();
        request.setArtifactType(PipelineRunImportService.METRIC_QUERIES_TYPE);
        request.setArtifactUid("beeatlas");
        request.setSource("manual");
        String json = entityType == null ? "{}" : "{\"entityType\":\"" + entityType + "\"}";
        try {
            request.setPayload(objectMapper.readTree(json));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return request;
    }

    private SourceMetricDto metricSource(String alias, String url) {
        ProductMetricDto product = new ProductMetricDto();
        product.setAlias(alias);
        product.setSourceMetric(url);
        SourceMetricDto dto = new SourceMetricDto();
        dto.setProducts(List.of(product));
        return dto;
    }

    private CreatePipelineRunRequest structurizrRequest(String payloadJson) {
        CreatePipelineRunRequest request = request(payloadJson);
        request.setArtifactType(PipelineRunImportService.STRUCTURIZR_SEQUENCE_TYPE);
        request.setArtifactUid("CHECKOUT");
        return request;
    }

    private CreatePipelineRunRequest request(String payloadJson) {
        CreatePipelineRunRequest request = new CreatePipelineRunRequest();
        request.setArtifactType(E2E_PLANTUML);
        request.setArtifactUid(UID);
        request.setSource("manual");
        try {
            request.setPayload(objectMapper.readTree(payloadJson));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return request;
    }

    private PipelineRun savedRun() {
        org.mockito.ArgumentCaptor<PipelineRun> captor = org.mockito.ArgumentCaptor.forClass(PipelineRun.class);
        verify(pipelineRunRepository).saveAndFlush(captor.capture());
        return captor.getValue();
    }

    private DataType dataType() {
        DataType type = new DataType();
        type.setId(1);
        type.setCode(E2E_PLANTUML);
        return type;
    }

    private Configuration manualConfiguration() {
        Configuration configuration = new Configuration();
        configuration.setId(9L);
        configuration.setCode("e2e-plantuml-manual");
        configuration.setArtifactType(E2E_PLANTUML);
        configuration.setScheduleIntervalSeconds(null);
        return configuration;
    }

    private SourceSystem sourceSystem() {
        SourceSystem system = new SourceSystem();
        system.setId(5);
        system.setCode("beeatlas-ui");
        return system;
    }
}
