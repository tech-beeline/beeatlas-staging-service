package ru.beeline.staging.pipeline.manual;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.beeline.staging.client.ProductServiceClient;
import ru.beeline.staging.domain.ArtifactBatch;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.canonical.ContainerVersion;
import ru.beeline.staging.domain.canonical.InterfaceVersion;
import ru.beeline.staging.domain.canonical.OperationVersion;
import ru.beeline.staging.domain.canonical.ProductVersion;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.dto.pipelinerun.UseCaseMappingRequest;
import ru.beeline.staging.exception.PipelineRunBadRequestException;
import ru.beeline.staging.exception.PipelineRunConflictException;
import ru.beeline.staging.exception.PipelineRunNotFoundException;
import ru.beeline.staging.pipeline.saver.ContainerMatchService;
import ru.beeline.staging.pipeline.saver.InterfaceMatchService;
import ru.beeline.staging.pipeline.saver.OperationMatchService;
import ru.beeline.staging.pipeline.saver.ProductMatchService;
import ru.beeline.staging.product.dto.ProductAliasSummary;
import ru.beeline.staging.product.dto.search.MatchedArchOperation;
import ru.beeline.staging.product.dto.search.OperationMatchCandidate;
import ru.beeline.staging.repository.ArtifactBatchRepository;
import ru.beeline.staging.repository.ImportDecisionRepository;
import ru.beeline.staging.repository.UseCaseCanonicalRepository;
import ru.beeline.staging.repository.canonical.OperationVersionRepository;
import ru.beeline.staging.service.ArtifactNoticeService;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static ru.beeline.staging.pipeline.manual.UseCaseReviewFixture.MATCHED_OPERATION_JSON;
import static ru.beeline.staging.pipeline.manual.UseCaseReviewFixture.RAW_DATA_REF_ID;
import static ru.beeline.staging.pipeline.manual.UseCaseReviewFixture.RUN_ID;
import static ru.beeline.staging.pipeline.manual.UseCaseReviewFixture.USECASE_VERSION_ID;
import static ru.beeline.staging.pipeline.manual.UseCaseReviewFixture.operationVersion;

class UseCaseMappingServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private UseCaseCanonicalRepository canonicalRepository;
    private OperationVersionRepository operationVersionRepository;
    private ImportDecisionRepository importDecisionRepository;
    private ArtifactNoticeService noticeService;
    private ProductServiceClient productServiceClient;
    private ProductMatchService productMatchService;
    private ContainerMatchService containerMatchService;
    private InterfaceMatchService interfaceMatchService;
    private OperationMatchService operationMatchService;
    private ArtifactBatchRepository artifactBatchRepository;
    private UseCaseMappingService service;
    private PipelineRun run;

    @BeforeEach
    void setUp() throws Exception {
        canonicalRepository = mock(UseCaseCanonicalRepository.class);
        operationVersionRepository = mock(OperationVersionRepository.class);
        importDecisionRepository = mock(ImportDecisionRepository.class);
        noticeService = mock(ArtifactNoticeService.class);
        productServiceClient = mock(ProductServiceClient.class);
        productMatchService = mock(ProductMatchService.class);
        containerMatchService = mock(ContainerMatchService.class);
        interfaceMatchService = mock(InterfaceMatchService.class);
        operationMatchService = mock(OperationMatchService.class);
        artifactBatchRepository = mock(ArtifactBatchRepository.class);

        run = UseCaseReviewFixture.run(objectMapper);
        when(canonicalRepository.findVersionByRunId(RUN_ID)).thenReturn(Optional.of(UseCaseReviewFixture.version()));
        when(canonicalRepository.findSteps(USECASE_VERSION_ID)).thenReturn(UseCaseReviewFixture.steps());
        when(operationVersionRepository.findById(4567L)).thenReturn(Optional.of(operationVersion(4567L, 123,
                "{\"type\":\"POST\",\"matched_operation\":" + MATCHED_OPERATION_JSON + "}")));
        when(operationVersionRepository.findById(4570L)).thenReturn(Optional.of(operationVersion(4570L, null,
                "{\"type\":\"POST\"}")));
        when(productServiceClient.searchMatchedOperations(any())).thenReturn(List.of(archOperation(321, 77)));

        service = new UseCaseMappingService(canonicalRepository, operationVersionRepository, importDecisionRepository,
                noticeService, productServiceClient, productMatchService, containerMatchService,
                interfaceMatchService, operationMatchService, artifactBatchRepository, objectMapper);
    }

    @Test
    @DisplayName("Красная операция → существующая: поиск в fdm-products по продукту, типу и path, привязка в версии операции")
    void mapsAnUnmappedOperationToAnExistingOne() {
        service.apply(run, mapExisting("O-02", "BC-2", "POST", "/api/v1/refund"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<OperationMatchCandidate>> candidates = ArgumentCaptor.forClass(List.class);
        verify(productServiceClient).searchMatchedOperations(candidates.capture());
        assertThat(candidates.getValue()).singleElement().satisfies(candidate -> {
            assertThat(candidate.getProductCode()).isEqualTo("BC-2");
            assertThat(candidate.getMethodType()).isEqualTo("POST");
            assertThat(candidate.getMethodName()).isEqualTo("/api/v1/refund");
        });

        OperationVersion saved = savedOperationVersion();
        assertThat(saved.getId()).isEqualTo(4570L);
        assertThat(saved.getConnectionOperationId()).isEqualTo(321);
        assertThat(saved.getConnectionInterfaceId()).isEqualTo(77);
        assertThat(saved.getJsonData()).contains("\"matched_operation\"").contains("\"operationId\":321")
                .contains("architect_decision").contains("\"type\":\"POST\"");
        verify(canonicalRepository).updateStepDecision(eq(891L), eq("architect_specified"), contains("321"));
        verify(importDecisionRepository).upsert(eq(RUN_ID), eq("O-02"), eq("map_existing"),
                contains("/api/v1/refund"), contains("321"));
        assertThat(savedNotice().code()).isEqualTo("usecase.saver.decision.map_existing");
    }

    @Test
    @DisplayName("Зелёная операция перепривязывается, решение ложится на все шаги этой операции")
    void remapsAMatchedOperationForAllItsSteps() {
        service.apply(run, mapExisting("O-01", "BC-2", "POST", "/api/v2/payments"));

        OperationVersion saved = savedOperationVersion();
        assertThat(saved.getId()).isEqualTo(4567L);
        assertThat(saved.getConnectionOperationId()).isEqualTo(321);
        verify(canonicalRepository).updateStepDecision(eq(890L), eq("architect_specified"), anyString());
        verify(canonicalRepository).updateStepDecision(eq(893L), eq("architect_specified"), anyString());
    }

    @Test
    @DisplayName("Красная операция → planned: шаги плановые, версия операции без привязки не трогается")
    void plansAnUnmappedOperation() {
        service.apply(run, planned("O-02"));

        verify(canonicalRepository).updateStepDecision(eq(891L), eq("planned"), anyString());
        verify(operationVersionRepository, never()).save(any());
        verify(importDecisionRepository).upsert(eq(RUN_ID), eq("O-02"), eq("planned"), isNull(), isNull());
        assertThat(savedNotice().code()).isEqualTo("usecase.saver.decision.planned");
    }

    @Test
    @DisplayName("planned по сопоставленной операции снимает привязку к fdm-products у версии операции")
    void plannedClearsAnExistingLink() {
        service.apply(run, planned("O-01"));

        OperationVersion saved = savedOperationVersion();
        assertThat(saved.getConnectionOperationId()).isNull();
        assertThat(saved.getConnectionInterfaceId()).isNull();
        assertThat(saved.getJsonData()).doesNotContain("matched_operation").contains("\"type\":\"POST\"");
        verify(canonicalRepository).updateStepDecision(eq(890L), eq("planned"), anyString());
        verify(canonicalRepository).updateStepDecision(eq(893L), eq("planned"), anyString());
    }

    @Test
    @DisplayName("planned доступен и для операции участника без продукта")
    void plansAnOperationWithoutAProduct() {
        service.apply(run, planned("O-03"));

        verify(canonicalRepository).updateStepDecision(eq(892L), eq("planned"), anyString());
        verifyNoInteractions(operationVersionRepository);
    }

    @Test
    @DisplayName("Участник → продукт: проверка в fdm-products, цепочка версий для его операций, шаги ждут решения по операции")
    void assignsAProductToAParticipant() {
        when(productServiceClient.getByAliases(List.of("BC-7"))).thenReturn(List.of(productSummary("BC-7", "CRM System")));
        ArtifactBatch batch = new ArtifactBatch();
        batch.setId(15L);
        when(artifactBatchRepository.findTopByArtifactUidAndArtifactTypeAndRawDataRefIdOrderByCreatedAtDesc(
                "UC-PAY", "usecase", RAW_DATA_REF_ID)).thenReturn(Optional.of(batch));
        ProductVersion productVersion = new ProductVersion();
        productVersion.setId(70L);
        when(productMatchService.matchOrCreate(eq("BC-7"), eq("BC-7"), eq("CRM System"), any(), any(), any(),
                eq(RAW_DATA_REF_ID), eq(15L), eq("main"))).thenReturn(productVersion);
        ContainerVersion containerVersion = new ContainerVersion();
        containerVersion.setId(71L);
        when(containerMatchService.matchOrCreate(eq("BC-7"), eq("BC-7"), any(), any(), any(), any(), eq(70L), any(),
                eq(RAW_DATA_REF_ID), eq(15L), eq("main"))).thenReturn(containerVersion);
        InterfaceVersion interfaceVersion = new InterfaceVersion();
        interfaceVersion.setId(72L);
        when(interfaceMatchService.matchOrCreate(anyString(), anyString(), any(), eq("POST /api/v1/clients/notify"),
                any(), any(), any(), any(), eq(71L), any(), eq(RAW_DATA_REF_ID), eq(15L), eq("main")))
                .thenReturn(interfaceVersion);
        when(operationMatchService.matchOrCreate(anyString(), anyString(), eq("/api/v1/clients/notify"), eq("POST"),
                any(), any(), any(), any(), any(), any(), eq(interfaceVersion), any(), eq(RAW_DATA_REF_ID), eq(15L),
                eq("main"), isNull(), isNull(), isNull()))
                .thenReturn(operationVersion(4600L, null, "{\"type\":\"POST\"}"));

        service.apply(run, product("crm", "BC-7"));

        verify(canonicalRepository).updateStepOperation(eq(892L), eq(4600L), contains("map_existing | planned"));
        verify(importDecisionRepository).upsert(eq(RUN_ID), eq("participant:crm"), eq("product"),
                contains("BC-7"), isNull());
        assertThat(savedNotice().code()).isEqualTo("usecase.saver.decision.product");
        verify(productServiceClient, never()).searchMatchedOperations(any());
    }

    @Test
    @DisplayName("Продукта нет в fdm-products — 400, канон не меняется")
    void rejectsAnUnknownProduct() {
        when(productServiceClient.getByAliases(List.of("BC-7"))).thenReturn(List.of());

        assertThatThrownBy(() -> service.apply(run, product("crm", "BC-7")))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessage("Продукт BC-7 не найден в fdm-products");
        verifyNoInteractions(productMatchService);
        verify(canonicalRepository, never()).updateStepOperation(anyLong(), anyLong(), anyString());
    }

    @Test
    @DisplayName("Участника нет в запуске — 404")
    void rejectsAnUnknownParticipant() {
        assertThatThrownBy(() -> service.apply(run, product("erp", "BC-7")))
                .isInstanceOf(PipelineRunNotFoundException.class)
                .hasMessage("Участник не найден в запуске: runId=42 participant=erp");
    }

    @Test
    @DisplayName("Операции нет в запуске — 404")
    void rejectsAnUnknownOperation() {
        assertThatThrownBy(() -> service.apply(run, planned("O-99")))
                .isInstanceOf(PipelineRunNotFoundException.class)
                .hasMessage("Операция не найдена в запуске: runId=42 operationId=O-99");
    }

    @Test
    @DisplayName("map_existing для операции участника без продукта — 400, в fdm-products не ходим")
    void rejectsMapExistingWithoutAProduct() {
        assertThatThrownBy(() -> service.apply(run, mapExisting("O-03", "BC-7", "POST", "/api/v1/clients/notify")))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessage("У участника crm не определён продукт — сначала выберите продукт (type=product) "
                        + "или отметьте операцию O-03 как planned");
        verify(productServiceClient, never()).searchMatchedOperations(any());
    }

    @Test
    @DisplayName("Операция не найдена в fdm-products — 400, канон не меняется")
    void rejectsAnOperationMissingInProducts() {
        MatchedArchOperation notFound = new MatchedArchOperation();
        notFound.setNotFound(true);
        when(productServiceClient.searchMatchedOperations(any())).thenReturn(List.of(notFound));

        assertThatThrownBy(() -> service.apply(run, mapExisting("O-02", "BC-2", "POST", "/api/v1/refund")))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessage("Операция POST /api/v1/refund не найдена в архитектуре продукта BC-2");
        verify(operationVersionRepository, never()).save(any());
        verify(canonicalRepository, never()).updateStepDecision(anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("Запуск без draft_json — 409, перезапустить импорт")
    void rejectsARunWithoutADraft() {
        run.setDraftJson(null);

        assertThatThrownBy(() -> service.apply(run, planned("O-02")))
                .isInstanceOf(PipelineRunConflictException.class)
                .hasMessage("У запуска нет контекста сверки: runId=42 — перезапустите импорт");
    }

    private OperationVersion savedOperationVersion() {
        ArgumentCaptor<OperationVersion> saved = ArgumentCaptor.forClass(OperationVersion.class);
        verify(operationVersionRepository).save(saved.capture());
        return saved.getValue();
    }

    @SuppressWarnings("unchecked")
    private ArtifactNotice savedNotice() {
        ArgumentCaptor<List<ArtifactNotice>> notices = ArgumentCaptor.forClass(List.class);
        verify(noticeService).saveNotices(eq(RAW_DATA_REF_ID), notices.capture());
        return notices.getValue().get(0);
    }

    private static UseCaseMappingRequest mapExisting(String operationId, String productAlias, String type,
                                                     String path) {
        UseCaseMappingRequest request = new UseCaseMappingRequest();
        request.setType("map_existing");
        request.setOperationId(operationId);
        UseCaseMappingRequest.Operation operation = new UseCaseMappingRequest.Operation();
        operation.setProductAlias(productAlias);
        operation.setType(type);
        operation.setPath(path);
        request.setOperation(operation);
        return request;
    }

    private static UseCaseMappingRequest planned(String operationId) {
        UseCaseMappingRequest request = new UseCaseMappingRequest();
        request.setType("planned");
        request.setOperationId(operationId);
        return request;
    }

    private static UseCaseMappingRequest product(String participant, String productAlias) {
        UseCaseMappingRequest request = new UseCaseMappingRequest();
        request.setType("product");
        request.setParticipant(participant);
        request.setProductAlias(productAlias);
        return request;
    }

    private static ProductAliasSummary productSummary(String alias, String name) {
        ProductAliasSummary summary = new ProductAliasSummary();
        summary.setId(7);
        summary.setAlias(alias);
        summary.setName(name);
        return summary;
    }

    private static MatchedArchOperation archOperation(int id, int interfaceId) {
        MatchedArchOperation operation = new MatchedArchOperation();
        operation.setId(id);
        operation.setName("/api/v1/refund");
        operation.setType("POST");
        operation.setProductCode("BC-2");
        MatchedArchOperation.Ref iface = new MatchedArchOperation.Ref();
        iface.setId(interfaceId);
        iface.setCode("payments-api");
        iface.setName("Payments API");
        operation.setInterfaceObj(iface);
        MatchedArchOperation.Ref container = new MatchedArchOperation.Ref();
        container.setCode("payments");
        operation.setContainer(container);
        MatchedArchOperation.ProductRef product = new MatchedArchOperation.ProductRef();
        product.setAlias("BC-2");
        product.setName("Payments");
        operation.setProduct(product);
        return operation;
    }
}
