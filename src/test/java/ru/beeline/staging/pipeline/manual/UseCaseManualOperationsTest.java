package ru.beeline.staging.pipeline.manual;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.canonical.OperationVersion;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.dto.usecase.ImportDecision;
import ru.beeline.staging.exception.PipelineRunBadRequestException;
import ru.beeline.staging.exception.PipelineRunConflictException;
import ru.beeline.staging.exception.PipelineRunNotFoundException;
import ru.beeline.staging.repository.ImportDecisionRepository;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.UseCaseCanonicalRepository;
import ru.beeline.staging.repository.UseCaseCanonicalRepository.StepRow;
import ru.beeline.staging.repository.UseCaseCanonicalRepository.UseCaseVersionRow;
import ru.beeline.staging.repository.canonical.OperationVersionRepository;
import ru.beeline.staging.service.ArtifactNoticeService;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static ru.beeline.staging.pipeline.manual.UseCaseReviewFixture.RUN_ID;
import static ru.beeline.staging.pipeline.manual.UseCaseReviewFixture.USECASE_VERSION_ID;

class UseCaseManualOperationsTest {

    private static final long LEGACY_RUN_ID = 7788L;
    private static final long LEGACY_RAW_DATA_REF_ID = 77L;
    private static final long LEGACY_VERSION_ID = 20L;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private UseCaseCanonicalRepository canonicalRepository;
    private OperationVersionRepository operationVersionRepository;
    private PipelineRunRepository pipelineRunRepository;
    private ImportDecisionRepository importDecisionRepository;
    private ArtifactNoticeService noticeService;
    private UseCaseManualOperations manualOperations;

    @BeforeEach
    void setUp() throws Exception {
        canonicalRepository = mock(UseCaseCanonicalRepository.class);
        operationVersionRepository = mock(OperationVersionRepository.class);
        pipelineRunRepository = mock(PipelineRunRepository.class);
        importDecisionRepository = mock(ImportDecisionRepository.class);
        noticeService = mock(ArtifactNoticeService.class);

        when(pipelineRunRepository.findById(RUN_ID)).thenReturn(Optional.of(UseCaseReviewFixture.run(objectMapper)));
        when(canonicalRepository.findVersionByRunId(RUN_ID)).thenReturn(Optional.of(UseCaseReviewFixture.version()));
        when(canonicalRepository.findSteps(USECASE_VERSION_ID)).thenReturn(UseCaseReviewFixture.steps());
        when(importDecisionRepository.findByRunId(RUN_ID)).thenReturn(List.of());

        PipelineRun legacyRun = new PipelineRun();
        legacyRun.setId(LEGACY_RUN_ID);
        legacyRun.setArtifactType("usecase");
        legacyRun.setArtifactUid("UC-001");
        legacyRun.setRawDataRefId(LEGACY_RAW_DATA_REF_ID);
        when(pipelineRunRepository.findById(LEGACY_RUN_ID)).thenReturn(Optional.of(legacyRun));
        when(canonicalRepository.findVersionByRunId(LEGACY_RUN_ID)).thenReturn(Optional.of(new UseCaseVersionRow(
                LEGACY_VERSION_ID, 1L, "UC-001", "Онлайн-заказ", "PRJ-1", "design",
                "{\"bi_step_code\":\"Step.00.00.02.08\"}")));
        when(canonicalRepository.findSteps(LEGACY_VERSION_ID)).thenReturn(List.of(legacyMatchedStep(),
                legacyUnmatchedStep()));
        when(operationVersionRepository.findById(102L)).thenReturn(Optional.of(legacyOperationVersion()));

        manualOperations = new UseCaseManualOperations(canonicalRepository, operationVersionRepository,
                pipelineRunRepository, noticeService, importDecisionRepository, objectMapper);
    }

    @Test
    @DisplayName("Контекст паузы — заголовок UseCase, ветка и единый список операций со статусами")
    void buildsASingleListOfOperations() {
        JsonNode context = manualOperations.pauseContext(RUN_ID);

        assertThat(context.path("usecase").path("code").asText()).isEqualTo("UC-PAY");
        assertThat(context.path("usecase").path("biStepCode").asText()).isEqualTo("BI-12");
        assertThat(context.path("branch").asText()).isEqualTo("main");
        assertThat(context.has("mapped")).isFalse();
        assertThat(context.has("unmapped")).isFalse();
        assertThat(texts(context.path("operations"), "operationId")).containsExactly("O-01", "O-02", "O-03", "O-04");
        assertThat(texts(context.path("operations"), "status"))
                .containsExactly("matched", "unmapped", "unmapped", "planned");
    }

    @Test
    @DisplayName("Найденная автоматически операция — matched/auto, привязка к fdm-products и все её шаги")
    void describesAMatchedOperationWithAllItsSteps() {
        JsonNode operation = operation("O-01");

        assertThat(operation.path("source").asText()).isEqualTo("auto");
        assertThat(operation.path("connectionOperation").path("id").asInt()).isEqualTo(123);
        assertThat(operation.path("connectionOperation").path("interfaceCode").asText()).isEqualTo("payments-api");
        assertThat(operation.path("operation").path("operationVersionId").asLong()).isEqualTo(4567L);
        assertThat(operation.path("operation").path("productName").asText()).isEqualTo("Payments");
        assertThat(operation.path("candidate").path("status").asText()).isEqualTo("matched");
        assertThat(operation.has("reason")).isFalse();
        assertThat(operation.has("suggestion")).isFalse();
        assertThat(texts(operation.path("steps"), "partId")).containsExactly("P-01", "P-04");
        assertThat(operation.path("steps").get(1).path("stepVersionId").asLong()).isEqualTo(893L);
        assertThat(operation.path("steps").get(1).path("scenarioType").asText()).isEqualTo("alternative");
    }

    @Test
    @DisplayName("Операции нет в ландшафте — unmapped, причина, map_existing | planned и данные версий операции и продукта")
    void describesAnUnmappedOperationWithItsVersionData() {
        JsonNode operation = operation("O-02");

        assertThat(operation.path("reason").asText()).contains("не найдена в архитектуре продукта BC-2");
        assertThat(operation.path("suggestion").asText()).isEqualTo("map_existing | planned");
        assertThat(operation.path("operation").path("operationVersionId").asLong()).isEqualTo(4570L);
        assertThat(operation.path("operation").path("name").asText()).isEqualTo("/api/v1/refunds");
        assertThat(operation.path("operation").path("type").asText()).isEqualTo("POST");
        assertThat(operation.path("operation").path("interfaceName").asText()).isEqualTo("POST /api/v1/refunds");
        assertThat(operation.path("operation").path("productAlias").asText()).isEqualTo("BC-2");
        assertThat(operation.has("connectionOperation")).isFalse();
        assertThat(operation.has("source")).isFalse();
        assertThat(operation.path("candidate").path("status").asText()).isEqualTo("not_found");
    }

    @Test
    @DisplayName("Получатель без продукта — unmapped, сначала продукт: product | planned, данных версий нет")
    void asksForAProductWhenTheParticipantIsUnknown() {
        JsonNode operation = operation("O-03");

        assertThat(operation.path("suggestion").asText()).isEqualTo("product | planned");
        assertThat(operation.path("reason").asText()).contains("'crm' не найден в CMDB");
        assertThat(operation.has("operation")).isFalse();
        assertThat(operation.path("toAlias").asText()).isEqualTo("crm");
    }

    @Test
    @DisplayName("Плановая операция — planned/architect_decision без привязки")
    void describesAPlannedOperation() {
        JsonNode operation = operation("O-04");

        assertThat(operation.path("source").asText()).isEqualTo("architect_decision");
        assertThat(operation.has("connectionOperation")).isFalse();
        assertThat(operation.has("suggestion")).isFalse();
    }

    @Test
    @DisplayName("Операция, указанная архитектором, — architect_specified/architect_decision с новой привязкой")
    void describesAnArchitectSpecifiedOperation() {
        List<StepRow> steps = new ArrayList<>(UseCaseReviewFixture.steps());
        String matched = "{\"operationId\":321,\"name\":\"/api/v2/payments\",\"type\":\"POST\","
                + "\"interfaceCode\":\"payments-api\",\"productAlias\":\"BC-2\",\"source\":\"architect_decision\"}";
        steps.set(0, UseCaseReviewFixture.paymentsStep(890L, "P-01", 1, "architect_specified", matched));
        steps.set(3, UseCaseReviewFixture.paymentsStep(893L, "P-04", 4, "architect_specified", matched));
        when(canonicalRepository.findSteps(USECASE_VERSION_ID)).thenReturn(steps);

        JsonNode operation = operation("O-01");

        assertThat(operation.path("status").asText()).isEqualTo("architect_specified");
        assertThat(operation.path("source").asText()).isEqualTo("architect_decision");
        assertThat(operation.path("connectionOperation").path("operationName").asText()).isEqualTo("/api/v2/payments");
    }

    @Test
    @DisplayName("Участники: из CMDB — source=cmdb, нераспознанный — без продукта")
    void listsParticipants() {
        JsonNode participants = manualOperations.pauseContext(RUN_ID).path("participants");

        assertThat(texts(participants, "alias")).containsExactly("front", "pay", "crm");
        assertThat(participants.get(1).path("source").asText()).isEqualTo("cmdb");
        assertThat(participants.get(1).path("productAlias").asText()).isEqualTo("BC-2");
        assertThat(participants.get(2).path("resolved").asBoolean()).isFalse();
        assertThat(participants.get(2).has("productAlias")).isFalse();
        assertThat(participants.get(2).has("source")).isFalse();
    }

    @Test
    @DisplayName("exists_unspecified и not_a_call — статус как есть, source=architect_decision, без привязки")
    void describesTheNewArchitectDecisions() {
        givenCrmStep("not_a_call");

        JsonNode notify = manualOperations.pauseContext(RUN_ID).path("operations").get(2);

        assertThat(notify.path("status").asText()).isEqualTo("not_a_call");
        assertThat(notify.path("source").asText()).isEqualTo("architect_decision");
        assertThat(notify.has("reason")).isFalse();
        assertThat(notify.has("connectionOperation")).isFalse();

        givenCrmStep("exists_unspecified");

        assertThat(manualOperations.pauseContext(RUN_ID).path("operations").get(2).path("status").asText())
                .isEqualTo("exists_unspecified");
    }

    @Test
    @DisplayName("Участник вне CMDB, все входящие вызовы которого not_a_call, — не «Не распознано»: resolved, source=not_a_call")
    void doesNotFlagAParticipantWithOnlyNonCalls() {
        givenCrmStep("not_a_call");

        JsonNode crm = manualOperations.pauseContext(RUN_ID).path("participants").get(2);

        assertThat(crm.path("resolved").asBoolean()).isTrue();
        assertThat(crm.has("productAlias")).isFalse();
        assertThat(crm.path("source").asText()).isEqualTo("not_a_call");
    }

    @Test
    @DisplayName("Участник вне CMDB с вызовом, по которому другое решение, остаётся нераспознанным")
    void keepsAParticipantUnresolvedWhenItHasOtherCalls() {
        givenCrmStep("exists_unspecified");

        JsonNode crm = manualOperations.pauseContext(RUN_ID).path("participants").get(2);

        assertThat(crm.path("resolved").asBoolean()).isFalse();
        assertThat(crm.has("source")).isFalse();
    }

    private void givenCrmStep(String callStatus) {
        List<StepRow> steps = new ArrayList<>(UseCaseReviewFixture.steps());
        steps.set(2, new StepRow(892L, "P-03", "POST /api/v1/clients/notify", 3, "main", callStatus, "action", "{}",
                null, null, null, null, null, null, null, null, null, null));
        when(canonicalRepository.findSteps(USECASE_VERSION_ID)).thenReturn(steps);
    }

    @Test
    @DisplayName("Продукт, выбранный архитектором, — участник resolved с source=architect_decision")
    void showsTheProductChosenByTheArchitect() {
        when(importDecisionRepository.findByRunId(RUN_ID)).thenReturn(List.of(new ImportDecision(5L, RUN_ID,
                "participant:crm", "product", "{\"productAlias\":\"BC-7\",\"productName\":\"CRM System\"}", null)));

        JsonNode crm = manualOperations.pauseContext(RUN_ID).path("participants").get(2);

        assertThat(crm.path("resolved").asBoolean()).isTrue();
        assertThat(crm.path("productAlias").asText()).isEqualTo("BC-7");
        assertThat(crm.path("productName").asText()).isEqualTo("CRM System");
        assertThat(crm.path("source").asText()).isEqualTo("architect_decision");
    }

    @Test
    @DisplayName("Запуск без draft_json — контекста сверки нет")
    void returnsNoContextWithoutADraft() {
        assertThat(manualOperations.pauseContext(LEGACY_RUN_ID)).isNull();
    }

    @Test
    @DisplayName("Запуск без записанной версии UseCase — контекста сверки нет")
    void returnsNoContextBeforeThePhaseOneWrite() {
        when(canonicalRepository.findVersionByRunId(RUN_ID)).thenReturn(Optional.empty());

        assertThat(manualOperations.pauseContext(RUN_ID)).isNull();
    }

    @Test
    @DisplayName("Usecase применяется и с несопоставленными операциями")
    void doesNotRequireAllPartsResolvedToApply() {
        assertThat(manualOperations.resolutionRequiredForApply()).isFalse();
    }

    @Test
    @DisplayName("/decisions: требуют решения — шаги без call_status")
    void listsUnmappedParts() {
        assertThat(manualOperations.unmappedParts(LEGACY_RUN_ID)).containsExactly("P-02");
    }

    @Test
    @DisplayName("/decisions: map_existing проставляет connection_operation_id операции и architect_specified шагу")
    void appliesMapExisting() {
        manualOperations.applyDecision(LEGACY_RUN_ID, decision(ImportDecision.MAP_EXISTING,
                "{\"stepVersionId\":2,\"type\":\"GET\",\"name\":\"/status\"}",
                "{\"id\":555,\"operationType\":\"GET\",\"operationName\":\"/status\","
                        + "\"interfaceCode\":\"orders_api\",\"productAlias\":\"BC-2\"}"));

        ArgumentCaptor<OperationVersion> saved = ArgumentCaptor.forClass(OperationVersion.class);
        verify(operationVersionRepository).save(saved.capture());
        assertThat(saved.getValue().getConnectionOperationId()).isEqualTo(555);
        assertThat(saved.getValue().getJsonData()).contains("\"matched_operation\"")
                .contains("\"operationId\":555").contains("architect_decision");
        verify(canonicalRepository).updateStepDecision(eq(2L), eq("architect_specified"), anyString());
        assertThat(savedNotice().code()).isEqualTo("usecase.saver.decision.map_existing");
    }

    @Test
    @DisplayName("/decisions: planned помечает шаг плановым и не трогает операцию")
    void appliesPlanned() {
        manualOperations.applyDecision(LEGACY_RUN_ID, decision(ImportDecision.PLANNED,
                "{\"stepVersionId\":2,\"type\":\"GET\",\"name\":\"/status\"}", null));

        verify(canonicalRepository).updateStepDecision(eq(2L), eq("planned"), anyString());
        verify(operationVersionRepository, never()).save(any());
        assertThat(savedNotice().code()).isEqualTo("usecase.saver.decision.planned");
    }

    @Test
    @DisplayName("/decisions: устаревший stepVersionId — 409, канон не меняется")
    void rejectsStaleContext() {
        assertThatThrownBy(() -> manualOperations.applyDecision(LEGACY_RUN_ID, decision(ImportDecision.MAP_EXISTING,
                "{\"stepVersionId\":999,\"type\":\"GET\",\"name\":\"/status\"}", "{\"id\":555}")))
                .isInstanceOf(PipelineRunConflictException.class)
                .hasMessageContaining("устарел");

        verify(canonicalRepository, never()).updateStepDecision(anyLong(), anyString(), anyString());
        assertThat(failureNotice().code()).isEqualTo("usecase.saver.decision.apply_failed");
    }

    @Test
    @DisplayName("/decisions: map_existing без connectionOperation.id — 400")
    void rejectsMapExistingWithoutConnection() {
        assertThatThrownBy(() -> manualOperations.applyDecision(LEGACY_RUN_ID, decision(ImportDecision.MAP_EXISTING,
                "{\"stepVersionId\":2,\"type\":\"GET\",\"name\":\"/status\"}", "{}")))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessageContaining("connectionOperation.id");
    }

    @Test
    @DisplayName("/decisions: решение по части, которой нет в каноне — 404")
    void rejectsAnUnknownPart() {
        assertThatThrownBy(() -> manualOperations.applyDecision(LEGACY_RUN_ID,
                new ImportDecision(null, LEGACY_RUN_ID, "P-99", ImportDecision.MAP_EXISTING,
                        "{\"stepVersionId\":2}", "{}")))
                .isInstanceOf(PipelineRunNotFoundException.class);
    }

    private JsonNode operation(String operationId) {
        for (JsonNode operation : manualOperations.pauseContext(RUN_ID).path("operations")) {
            if (operationId.equals(operation.path("operationId").asText())) {
                return operation;
            }
        }
        throw new AssertionError("Нет операции " + operationId);
    }

    private static List<String> texts(JsonNode array, String field) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.path(field).asText()));
        return values;
    }

    private ImportDecision decision(String type, String targetJson, String connectionJson) {
        return new ImportDecision(null, LEGACY_RUN_ID, "P-02", type, targetJson, connectionJson);
    }

    private ArtifactNotice failureNotice() {
        ArgumentCaptor<ArtifactNotice> notice = ArgumentCaptor.forClass(ArtifactNotice.class);
        verify(noticeService).saveNoticeInNewTransaction(eq(LEGACY_RAW_DATA_REF_ID), notice.capture());
        return notice.getValue();
    }

    @SuppressWarnings("unchecked")
    private ArtifactNotice savedNotice() {
        ArgumentCaptor<List<ArtifactNotice>> notices = ArgumentCaptor.forClass(List.class);
        verify(noticeService).saveNotices(eq(LEGACY_RAW_DATA_REF_ID), notices.capture());
        return notices.getValue().get(0);
    }

    private static OperationVersion legacyOperationVersion() {
        OperationVersion version = new OperationVersion();
        version.setId(102L);
        version.setName("/status");
        version.setJsonData("{\"type\":\"GET\"}");
        return version;
    }

    private static StepRow legacyMatchedStep() {
        return new StepRow(1L, "P-01", "POST /orders", 1, "main", "confirmed", "action",
                "{\"operation_code\":\"/orders\"}", 101L, "/orders", "POST", 4242,
                "{\"operationId\":4242,\"name\":\"/orders\",\"type\":\"POST\",\"interfaceCode\":\"orders_api\"}",
                "iface-1", "BC-2", "BC-2", "POST /orders", "Заказы");
    }

    private static StepRow legacyUnmatchedStep() {
        return new StepRow(2L, "P-02", "GET /status", 2, "main", null, "action",
                "{\"reason\":\"Операция GET /status не найдена в архитектуре продукта BC-2\"}",
                102L, "/status", "GET", null, null, "iface-1", "BC-2", "BC-2", "GET /status", "Заказы");
    }
}
