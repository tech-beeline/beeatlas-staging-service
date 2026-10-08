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
import ru.beeline.staging.pipeline.transformer.PlantUmlE2eDecomposer;
import ru.beeline.staging.product.dto.ProductAliasSummary;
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

        service = new UseCaseMappingService(canonicalRepository, operationVersionRepository, importDecisionRepository,
                noticeService, productServiceClient, productMatchService, containerMatchService,
                interfaceMatchService, operationMatchService, artifactBatchRepository, objectMapper);
    }

    @Test
    @DisplayName("Красная операция → выбранная пользователем: id операции fdm-products ложится в версию операции, в продукты не ходим")
    void mapsAnUnmappedOperationToTheChosenOne() {
        service.apply(run, mapExisting("O-02", 321));

        OperationVersion saved = savedOperationVersion();
        assertThat(saved.getId()).isEqualTo(4570L);
        assertThat(saved.getConnectionOperationId()).isEqualTo(321);
        assertThat(saved.getConnectionInterfaceId()).isEqualTo(77);
        assertThat(saved.getJsonData()).contains("\"matched_operation\"").contains("\"operationId\":321")
                .contains("\"name\":\"/api/v1/refund\"").contains("\"interfaceCode\":\"payments-api\"")
                .contains("architect_decision").contains("\"type\":\"POST\"");
        verify(canonicalRepository).updateStepDecision(eq(891L), eq("architect_specified"), contains("321"));
        verify(importDecisionRepository).upsert(eq(RUN_ID), eq("O-02"), eq("map_existing"), isNull(),
                contains("\"id\":321"));
        assertThat(savedNotice().code()).isEqualTo("usecase.saver.decision.map_existing");
        verifyNoInteractions(productServiceClient);
    }

    @Test
    @DisplayName("Передан только id операции — привязка ставится, интерфейс fdm-products остаётся пустым")
    void mapsByTheIdAlone() {
        UseCaseMappingRequest request = mapExisting("O-02", 321);
        UseCaseMappingRequest.ConnectionOperation connection = new UseCaseMappingRequest.ConnectionOperation();
        connection.setId(321);
        request.setConnectionOperation(connection);

        service.apply(run, request);

        OperationVersion saved = savedOperationVersion();
        assertThat(saved.getConnectionOperationId()).isEqualTo(321);
        assertThat(saved.getConnectionInterfaceId()).isNull();
        assertThat(saved.getJsonData()).contains("\"operationId\":321").contains("architect_decision");
    }

    @Test
    @DisplayName("Зелёная операция перепривязывается, решение ложится на все шаги этой операции")
    void remapsAMatchedOperationForAllItsSteps() {
        service.apply(run, mapExisting("O-01", 321));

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
    @DisplayName("map_existing для операции участника без продукта — 400, канон не меняется")
    void rejectsMapExistingWithoutAProduct() {
        assertThatThrownBy(() -> service.apply(run, mapExisting("O-03", 321)))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessage("У участника crm не определён продукт — сначала выберите продукт (type=product) "
                        + "или отметьте операцию O-03 как planned");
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

    @Test
    @DisplayName("exists_unspecified: шаги exists_unspecified, решение по операции, версия без привязки не трогается")
    void marksAnOperationAsExistingButUnspecified() {
        service.apply(run, decision("exists_unspecified", "O-02"));

        verify(canonicalRepository).updateStepDecision(eq(891L), eq("exists_unspecified"), anyString());
        verify(operationVersionRepository, never()).save(any());
        verify(importDecisionRepository).upsert(eq(RUN_ID), eq("O-02"), eq("exists_unspecified"), isNull(), isNull());
        assertThat(savedNotice().code()).isEqualTo("usecase.saver.decision.exists_unspecified");
        verifyNoInteractions(productServiceClient);
    }

    @Test
    @DisplayName("exists_unspecified по сопоставленной операции снимает привязку к fdm-products")
    void existsUnspecifiedClearsAnExistingLink() {
        service.apply(run, decision("exists_unspecified", "O-01"));

        OperationVersion saved = savedOperationVersion();
        assertThat(saved.getConnectionOperationId()).isNull();
        assertThat(saved.getJsonData()).doesNotContain("matched_operation");
        verify(canonicalRepository).updateStepDecision(eq(890L), eq("exists_unspecified"), anyString());
        verify(canonicalRepository).updateStepDecision(eq(893L), eq("exists_unspecified"), anyString());
    }

    @Test
    @DisplayName("not_a_call: шаги not_a_call и для участника без продукта, продукт не назначается")
    void marksAStepAsNotACall() {
        service.apply(run, decision("not_a_call", "O-03"));

        verify(canonicalRepository).updateStepDecision(eq(892L), eq("not_a_call"), anyString());
        verify(importDecisionRepository).upsert(eq(RUN_ID), eq("O-03"), eq("not_a_call"), isNull(), isNull());
        verify(importDecisionRepository, never()).upsert(eq(RUN_ID), eq("participant:crm"), anyString(), any(), any());
        assertThat(savedNotice().code()).isEqualTo("usecase.saver.decision.not_a_call");
        verifyNoInteractions(operationVersionRepository, productServiceClient);
    }

    @Test
    @DisplayName("develop: цепочка версий только для этой операции, шаги planned с требованиями, участник не меняется")
    void plansADevelopmentForOneOperation() {
        givenDevelopChain("REST");

        service.apply(run, develop("O-03", "REST"));

        verify(interfaceMatchService).matchOrCreate(eq("loyalty_api.loyalty.loy"), eq("loyalty_api.loyalty.loy"),
                eq("REST"), eq("Сервис бонусов"), any(), any(), any(), any(), eq(71L), any(), eq(RAW_DATA_REF_ID),
                eq(15L), eq("main"));
        verify(canonicalRepository).updateStepOperation(eq(892L), eq(4600L), anyString());
        ArgumentCaptor<String> patch = ArgumentCaptor.forClass(String.class);
        verify(canonicalRepository).updateStepDecision(eq(892L), eq("planned"), patch.capture());
        assertThat(patch.getValue()).contains("\"requirements\":\"Принимает id абонента и сумму\"")
                .contains("\"interface_name\":\"Сервис бонусов\"").contains("\"protocol\":\"REST\"");
        verify(importDecisionRepository).upsert(eq(RUN_ID), eq("O-03"), eq("develop"), contains("beeatlas"), isNull());
        verify(importDecisionRepository, never()).upsert(eq(RUN_ID), eq("participant:crm"), anyString(), any(), any());
        assertThat(savedNotice().code()).isEqualTo("usecase.saver.decision.develop");
    }

    @Test
    @DisplayName("develop без протокола — интерфейс с протоколом UNKNOWN")
    void developDefaultsTheProtocol() {
        givenDevelopChain("UNKNOWN");

        service.apply(run, develop("O-03", null));

        verify(interfaceMatchService).matchOrCreate(anyString(), anyString(), eq("UNKNOWN"), any(), any(), any(),
                any(), any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("develop без кода интерфейса у операции без интерфейса — код по типу и пути, как в разборе диаграммы")
    void developDerivesTheInterfaceCodeFromTheCall() {
        String interfaceCode = PlantUmlE2eDecomposer.interfaceCode("POST", "/api/v1/clients/notify");
        givenDevelopChain("UNKNOWN", interfaceCode);
        UseCaseMappingRequest request = develop("O-03", null);
        request.setInterfaceCode(null);
        request.setInterfaceName(null);

        service.apply(run, request);

        verify(interfaceMatchService).matchOrCreate(eq(interfaceCode), eq(interfaceCode), eq("UNKNOWN"),
                eq(interfaceCode), any(), any(), any(), any(), eq(71L), any(), eq(RAW_DATA_REF_ID), eq(15L),
                eq("main"));
        verify(importDecisionRepository).upsert(eq(RUN_ID), eq("O-03"), eq("develop"), contains(interfaceCode),
                isNull());
    }

    @Test
    @DisplayName("develop без кода интерфейса у операции с интерфейсом — интерфейс операции")
    void developTakesTheInterfaceOfTheOperation() {
        givenDevelopChain("UNKNOWN", "8d0e77b1");
        UseCaseMappingRequest request = develop("O-02", null);
        request.setInterfaceCode(" ");

        service.apply(run, request);

        verify(interfaceMatchService).matchOrCreate(eq("8d0e77b1"), eq("8d0e77b1"), eq("UNKNOWN"), any(), any(),
                any(), any(), any(), eq(71L), any(), eq(RAW_DATA_REF_ID), eq(15L), eq("main"));
    }

    @Test
    @DisplayName("develop по операции участника с продуктом не трогает другие его операции")
    void developTouchesOnlyItsOperation() {
        givenDevelopChain("REST");

        service.apply(run, develop("O-02", "REST"));

        verify(canonicalRepository).updateStepOperation(eq(891L), eq(4600L), anyString());
        verify(canonicalRepository, never()).updateStepOperation(eq(890L), anyLong(), anyString());
        verify(canonicalRepository, never()).updateStepOperation(eq(893L), anyLong(), anyString());
        verify(canonicalRepository, never()).updateStepOperation(eq(894L), anyLong(), anyString());
    }

    @Test
    @DisplayName("develop: продукта нет в fdm-products — 400, канон не меняется")
    void developRejectsAnUnknownProduct() {
        when(productServiceClient.getByAliases(List.of("beeatlas"))).thenReturn(List.of());

        assertThatThrownBy(() -> service.apply(run, develop("O-03", "REST")))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessage("Продукт beeatlas не найден в fdm-products");
        verifyNoInteractions(productMatchService);
        verify(canonicalRepository, never()).updateStepOperation(anyLong(), anyLong(), anyString());
        verify(canonicalRepository, never()).updateStepDecision(anyLong(), anyString(), anyString());
    }

    private void givenDevelopChain(String protocol) {
        givenDevelopChain(protocol, "loyalty_api.loyalty.loy");
    }

    private void givenDevelopChain(String protocol, String interfaceCode) {
        when(productServiceClient.getByAliases(List.of("beeatlas")))
                .thenReturn(List.of(productSummary("beeatlas", "BeeAtlas")));
        ArtifactBatch batch = new ArtifactBatch();
        batch.setId(15L);
        when(artifactBatchRepository.findTopByArtifactUidAndArtifactTypeAndRawDataRefIdOrderByCreatedAtDesc(
                "UC-PAY", "usecase", RAW_DATA_REF_ID)).thenReturn(Optional.of(batch));
        ProductVersion productVersion = new ProductVersion();
        productVersion.setId(70L);
        when(productMatchService.matchOrCreate(eq("beeatlas"), eq("beeatlas"), eq("BeeAtlas"), any(), any(), any(),
                eq(RAW_DATA_REF_ID), eq(15L), eq("main"))).thenReturn(productVersion);
        ContainerVersion containerVersion = new ContainerVersion();
        containerVersion.setId(71L);
        when(containerMatchService.matchOrCreate(eq("beeatlas"), eq("beeatlas"), any(), any(), any(), any(), eq(70L),
                any(), eq(RAW_DATA_REF_ID), eq(15L), eq("main"))).thenReturn(containerVersion);
        InterfaceVersion interfaceVersion = new InterfaceVersion();
        interfaceVersion.setId(72L);
        when(interfaceMatchService.matchOrCreate(eq(interfaceCode), eq(interfaceCode),
                eq(protocol), any(), any(), any(), any(), any(), eq(71L), any(), eq(RAW_DATA_REF_ID), eq(15L),
                eq("main"))).thenReturn(interfaceVersion);
        when(operationMatchService.matchOrCreate(anyString(), anyString(), anyString(), anyString(), any(), any(),
                any(), any(), any(), any(), eq(interfaceVersion), any(), eq(RAW_DATA_REF_ID), eq(15L), eq("main"),
                isNull(), isNull(), isNull())).thenReturn(operationVersion(4600L, null, "{\"type\":\"POST\"}"));
    }

    private static UseCaseMappingRequest decision(String type, String operationId) {
        UseCaseMappingRequest request = new UseCaseMappingRequest();
        request.setType(type);
        request.setOperationId(operationId);
        return request;
    }

    private static UseCaseMappingRequest develop(String operationId, String protocol) {
        UseCaseMappingRequest request = decision("develop", operationId);
        request.setProductAlias("beeatlas");
        request.setInterfaceCode("loyalty_api.loyalty.loy");
        request.setInterfaceName("Сервис бонусов");
        request.setProtocol(protocol);
        request.setRequirements("Принимает id абонента и сумму");
        return request;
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

    private static UseCaseMappingRequest mapExisting(String operationId, int connectionOperationId) {
        UseCaseMappingRequest request = new UseCaseMappingRequest();
        request.setType("map_existing");
        request.setOperationId(operationId);
        UseCaseMappingRequest.ConnectionOperation connection = new UseCaseMappingRequest.ConnectionOperation();
        connection.setId(connectionOperationId);
        connection.setInterfaceId(77);
        connection.setOperationType("POST");
        connection.setOperationName("/api/v1/refund");
        connection.setInterfaceCode("payments-api");
        connection.setContainerCode("payments");
        connection.setProductAlias("BC-2");
        request.setConnectionOperation(connection);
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
}
