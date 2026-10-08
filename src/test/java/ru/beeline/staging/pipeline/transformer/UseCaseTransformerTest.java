package ru.beeline.staging.pipeline.transformer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.client.ProductServiceClient;
import ru.beeline.staging.dto.e2e.E2ePlantUmlPauseContext;
import ru.beeline.staging.dto.notice.TransformResult;
import ru.beeline.staging.dto.usecase.UseCaseDraft;
import ru.beeline.staging.e2e.CmdbAliasLookup;
import ru.beeline.staging.e2e.PlantUmlDiagramParser;
import ru.beeline.staging.pipeline.StageContext;
import ru.beeline.staging.product.dto.search.MatchedArchOperation;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UseCaseTransformerTest {

    private static final String DIAGRAM = """
            @startuml
            actor Architect
            participant "web.BC-1" as web
            participant "api.BC-2" as api
            Architect -> web: Открывает форму
            web -> api: POST /orders
            alt успех
              api -> web: GET /status
            end
            @enduml
            """;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private CmdbAliasLookup cmdbAliasLookup;
    private ProductServiceClient productServiceClient;
    private UseCaseTransformer transformer;

    @BeforeEach
    void setUp() {
        cmdbAliasLookup = mock(CmdbAliasLookup.class);
        productServiceClient = mock(ProductServiceClient.class);
        when(cmdbAliasLookup.resolveAll(anySet())).thenReturn(Map.of(
                "web.BC-1", new CmdbAliasLookup.ResolvedParticipant("web", "Web",
                        CmdbAliasLookup.ResolvedParticipant.Kind.SYSTEM, "BC-1"),
                "api.BC-2", new CmdbAliasLookup.ResolvedParticipant("api", "Api",
                        CmdbAliasLookup.ResolvedParticipant.Kind.SYSTEM, "BC-2")));
        when(productServiceClient.searchMatchedOperations(any())).thenReturn(List.of());
        transformer = new UseCaseTransformer(new PlantUmlDiagramParser(), cmdbAliasLookup, productServiceClient,
                objectMapper);
    }

    @Test
    @DisplayName("Каждое сообщение даёт шаг со своей операцией; сопоставленная операция несёт connectionOperationId и connectionInterfaceId")
    void buildsStepsAndOperations() {
        when(productServiceClient.searchMatchedOperations(any())).thenReturn(List.of(match("BC-2", "/orders", "POST")));

        TransformResult result = transformer.transform("UC-001", DIAGRAM, context("design"));
        UseCaseSnapshot snapshot = (UseCaseSnapshot) result.snapshot();

        assertThat(snapshot.getBranch()).isEqualTo("design");
        assertThat(snapshot.getUsecase().getCode()).isEqualTo("UC-001");
        assertThat(snapshot.getUsecase().getProjectCode()).isEqualTo("PRJ-1");
        assertThat(snapshot.getSteps()).extracting(UseCaseSnapshot.Step::getPartId)
                .containsExactly("P-01", "P-02", "P-03");

        UseCaseSnapshot.Step order = snapshot.getSteps().get(1);
        assertThat(order.getOperationType()).isEqualTo("POST");
        assertThat(order.getOperationName()).isEqualTo("/orders");
        assertThat(order.getProductAlias()).isEqualTo("BC-2");
        assertThat(order.getCalleeOperationExtUid()).isNotBlank();
        assertThat(order.getReason()).isNull();

        UseCaseSnapshot.Step status = snapshot.getSteps().get(2);
        assertThat(status.getScenarioType()).isEqualTo("alternative");
        assertThat(status.getStepType()).isEqualTo("condition");
        assertThat(status.getCallerOperationExtUid()).isEqualTo(order.getCalleeOperationExtUid());
        assertThat(status.getReason()).contains("не найдена в архитектуре");

        assertThat(snapshot.getEntities().getOperations())
                .filteredOn(operation -> "/orders".equals(operation.getName()))
                .singleElement()
                .satisfies(operation -> {
                    assertThat(operation.getConnectionOperationId()).isEqualTo(4242);
                    assertThat(operation.getConnectionInterfaceId()).isEqualTo(7);
                    assertThat(operation.getMatchedOperation()).containsEntry("productAlias", "BC-2")
                            .containsEntry("source", "auto");
                });
        assertThat(snapshot.getEntities().getProducts()).extracting(E2ESequenceSnapshot.ProductDraft::getUid)
                .contains("BC-1", "BC-2");
    }

    @Test
    @DisplayName("Сообщение без HTTP/SOAP/gRPC-вызова сохраняется операцией типа UNKNOWN и остаётся без архитектурной связи")
    void keepsUnknownRequestsAsOperations() {
        TransformResult result = transformer.transform("UC-001", DIAGRAM, context("main"));
        UseCaseSnapshot snapshot = (UseCaseSnapshot) result.snapshot();

        UseCaseSnapshot.Step free = snapshot.getSteps().get(0);
        assertThat(free.getOperationType()).isEqualTo("UNKNOWN");
        assertThat(free.getOperationName()).isEqualTo("Открывает форму");
        assertThat(free.getReason()).contains("не распознан вызов");
        assertThat(result.notices()).extracting("code").contains(UseCaseTransformer.UNKNOWN_REQUEST);
    }

    @Test
    @DisplayName("SOAP- и gRPC-вызовы получают свой тип, имя — слово после типа, и сопоставляются с архитектурой")
    void recognizesSoapAndGrpcCalls() {
        when(productServiceClient.searchMatchedOperations(any()))
                .thenReturn(List.of(match("BC-2", "createOrder", "SOAP")));

        TransformResult result = transformer.transform("UC-001", """
                @startuml
                participant "web.BC-1" as web
                participant "api.BC-2" as api
                web -> api: Отправляет SOAP createOrder в систему заказов
                api -> web: grpc Status/Get
                @enduml
                """, context("main"));
        UseCaseSnapshot snapshot = (UseCaseSnapshot) result.snapshot();

        assertThat(snapshot.getSteps())
                .extracting(UseCaseSnapshot.Step::getOperationType, UseCaseSnapshot.Step::getOperationName)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("SOAP", "createOrder"),
                        org.assertj.core.groups.Tuple.tuple("gRPC", "Status/Get"));
        assertThat(snapshot.getSteps().get(0).getReason()).isNull();
        assertThat(snapshot.getSteps().get(1).getReason()).contains("не найдена в архитектуре");
        assertThat(snapshot.getEntities().getOperations())
                .filteredOn(operation -> "createOrder".equals(operation.getName()))
                .singleElement()
                .satisfies(operation -> assertThat(operation.getConnectionOperationId()).isEqualTo(4242));
        assertThat(result.notices()).extracting("code").doesNotContain(UseCaseTransformer.UNKNOWN_REQUEST);
    }

    @Test
    @DisplayName("Снапшот сериализуется без null-полей и читается обратно")
    void serializesSnapshot() throws Exception {
        TransformResult result = transformer.transform("UC-001", DIAGRAM, context(null));

        String json = objectMapper.writeValueAsString(result.snapshot());
        UseCaseSnapshot roundTrip = objectMapper.readValue(json, UseCaseSnapshot.class);
        assertThat(roundTrip.getBranch()).isEqualTo("main");
        assertThat(roundTrip.getSteps()).hasSize(3);
    }

    @Test
    @DisplayName("Недоступный поиск сопоставлений — error-замечание, снапшота нет")
    void reportsSearchFailure() {
        when(productServiceClient.searchMatchedOperations(any())).thenThrow(new IllegalStateException("products down"));

        TransformResult result = transformer.transform("UC-001", DIAGRAM, context("main"));

        assertThat(result.snapshot()).isNull();
        assertThat(result.notices()).extracting("code").contains(UseCaseTransformer.SEARCH_UNAVAILABLE);
    }

    @Test
    @DisplayName("Нераспарсиваемая диаграмма — error-замечание, снапшота нет")
    void reportsParseFailure() {
        TransformResult result = transformer.transform("UC-001", "not a diagram", context("main"));

        assertThat(result.snapshot()).isNull();
        assertThat(result.notices()).singleElement()
                .satisfies(notice -> assertThat(notice.code()).isEqualTo(UseCaseTransformer.PARSE_FAILED));
    }

    private static final String DRAFT_DIAGRAM = """
            @startuml
            participant "front.BC-1" as front
            participant "pay.BC-2" as pay
            participant "CRM" as crm
            front -> pay: POST /api/v1/payments
            front -> pay: POST /api/v1/refunds
            pay -> crm: POST /api/v1/clients/notify
            alt повтор
              front -> pay: POST /api/v1/payments
            end
            front -> pay: Проверяет статус
            @enduml
            """;

    @Test
    @DisplayName("draft_json: одна стрелка, встреченная несколько раз, — одна операция со всеми своими шагами")
    void groupsRepeatedCallsIntoOneOperation() {
        UseCaseDraft draft = draft(List.of(match("BC-2", "/api/v1/payments", "POST")));

        assertThat(draft.operations()).extracting(UseCaseDraft.Operation::operationId)
                .containsExactly("O-01", "O-02", "O-03", "O-04");
        UseCaseDraft.Operation payments = draft.operations().get(0);
        assertThat(payments.toAlias()).isEqualTo("pay");
        assertThat(payments.type()).isEqualTo("POST");
        assertThat(payments.path()).isEqualTo("/api/v1/payments");
        assertThat(payments.partIds()).containsExactly("P-01", "P-04");
        assertThat(draft.steps()).extracting(UseCaseDraft.Step::partId, UseCaseDraft.Step::operationId)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("P-01", "O-01"),
                        org.assertj.core.groups.Tuple.tuple("P-02", "O-02"),
                        org.assertj.core.groups.Tuple.tuple("P-03", "O-03"),
                        org.assertj.core.groups.Tuple.tuple("P-04", "O-01"),
                        org.assertj.core.groups.Tuple.tuple("P-05", "O-04"));
        assertThat(draft.steps().get(3).scenarioType()).isEqualTo("alternative");
        assertThat(draft.steps().get(3).fromAlias()).isEqualTo("front");
        assertThat(draft.steps().get(3).toAlias()).isEqualTo("pay");
    }

    @Test
    @DisplayName("draft_json: найденная в fdm-products операция — matched с операцией и интерфейсом из справочника")
    void marksMatchedOperation() {
        UseCaseDraft.Operation payments = draft(List.of(match("BC-2", "/api/v1/payments", "POST")))
                .operations().get(0);

        assertThat(payments.match().status()).isEqualTo(E2ePlantUmlPauseContext.MATCHED);
        assertThat(payments.match().connectionOperationId()).isEqualTo(4242);
        assertThat(payments.match().interfaceCode()).isEqualTo("orders_api.api.BC-2");
        assertThat(payments.match().productAlias()).isEqualTo("BC-2");
        assertThat(payments.productAlias()).isEqualTo("BC-2");
        assertThat(payments.extUid()).isNotBlank();
        assertThat(payments.reason()).isNull();
        assertThat(payments.unknown()).isFalse();
    }

    @Test
    @DisplayName("draft_json: операции нет в ландшафте — not_found с причиной, продукт получателя известен")
    void marksOperationNotInLandscape() {
        UseCaseDraft.Operation refunds = draft(List.of()).operations().get(1);

        assertThat(refunds.match().status()).isEqualTo(E2ePlantUmlPauseContext.NOT_FOUND);
        assertThat(refunds.productAlias()).isEqualTo("BC-2");
        assertThat(refunds.extUid()).isNotBlank();
        assertThat(refunds.reason()).contains("не найдена в архитектуре продукта BC-2");
    }

    @Test
    @DisplayName("draft_json: получатель не найден в CMDB — not_found без продукта и без операции в каноне")
    void marksOperationOfUnresolvedParticipant() {
        UseCaseDraft.Operation notify = draft(List.of()).operations().get(2);

        assertThat(notify.toAlias()).isEqualTo("crm");
        assertThat(notify.match().status()).isEqualTo(E2ePlantUmlPauseContext.NOT_FOUND);
        assertThat(notify.productAlias()).isNull();
        assertThat(notify.extUid()).isNull();
        assertThat(notify.reason()).contains("'crm' не найден в CMDB");
    }

    @Test
    @DisplayName("draft_json: нераспознанный вызов — not_found с признаком unknown")
    void marksUnknownCall() {
        UseCaseDraft.Operation free = draft(List.of()).operations().get(3);

        assertThat(free.unknown()).isTrue();
        assertThat(free.type()).isEqualTo("UNKNOWN");
        assertThat(free.path()).isEqualTo("Проверяет статус");
        assertThat(free.match().status()).isEqualTo(E2ePlantUmlPauseContext.NOT_FOUND);
        assertThat(free.reason()).contains("не распознан вызов");
    }

    @Test
    @DisplayName("draft_json: участники с продуктами из CMDB, нераспознанный — resolved=false без продукта")
    void listsParticipants() {
        UseCaseDraft draft = draft(List.of());

        assertThat(draft.participants())
                .extracting(UseCaseDraft.Participant::alias, UseCaseDraft.Participant::resolved,
                        UseCaseDraft.Participant::productAlias)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("front", true, "BC-1"),
                        org.assertj.core.groups.Tuple.tuple("pay", true, "BC-2"),
                        org.assertj.core.groups.Tuple.tuple("crm", false, null));
        assertThat(draft.participants().get(1).productName()).isEqualTo("Payments");
        assertThat(draft.participants().get(2).name()).isEqualTo("CRM");
        assertThat(draft.usecase().code()).isEqualTo("UC-001");
        assertThat(draft.usecase().projectCode()).isEqualTo("PRJ-1");
        assertThat(draft.usecase().branch()).isEqualTo("main");
    }

    @Test
    @DisplayName("draft_json: вызывающая операция шага — последняя операция, пришедшая на вызывающего участника")
    void tracksTheCallerOperation() {
        UseCaseDraft draft = draft(List.of());

        assertThat(draft.steps()).extracting(UseCaseDraft.Step::partId, UseCaseDraft.Step::callerOperationId)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("P-01", null),
                        org.assertj.core.groups.Tuple.tuple("P-02", null),
                        org.assertj.core.groups.Tuple.tuple("P-03", "O-02"),
                        org.assertj.core.groups.Tuple.tuple("P-04", null),
                        org.assertj.core.groups.Tuple.tuple("P-05", null));
    }

    @Test
    @DisplayName("draft_json сериализуется и читается обратно; связи с каноном до saver пустые")
    void serializesDraft() throws Exception {
        UseCaseDraft draft = draft(List.of(match("BC-2", "/api/v1/payments", "POST")));

        UseCaseDraft roundTrip = objectMapper.readValue(objectMapper.writeValueAsString(draft), UseCaseDraft.class);

        assertThat(roundTrip).isEqualTo(draft);
        assertThat(roundTrip.operations()).allSatisfy(operation -> assertThat(operation.operationVersionId()).isNull());
        assertThat(roundTrip.steps()).allSatisfy(step -> assertThat(step.stepVersionId()).isNull());
    }

    private UseCaseDraft draft(List<MatchedArchOperation> matches) {
        when(cmdbAliasLookup.resolveAll(anySet())).thenReturn(Map.of(
                "front.BC-1", new CmdbAliasLookup.ResolvedParticipant("front", "Front",
                        CmdbAliasLookup.ResolvedParticipant.Kind.SYSTEM, "BC-1"),
                "pay.BC-2", new CmdbAliasLookup.ResolvedParticipant("pay", "Payments",
                        CmdbAliasLookup.ResolvedParticipant.Kind.SYSTEM, "BC-2")));
        when(productServiceClient.searchMatchedOperations(any())).thenReturn(matches);
        TransformResult result = transformer.transform("UC-001", DRAFT_DIAGRAM, context("main"));
        return (UseCaseDraft) result.pauseContext();
    }

    private MatchedArchOperation match(String productCode, String path, String method) {
        MatchedArchOperation matched = new MatchedArchOperation();
        matched.setId(4242);
        matched.setName(path);
        matched.setType(method);
        matched.setProductCode(productCode);
        MatchedArchOperation.Ref iface = new MatchedArchOperation.Ref();
        iface.setId(7);
        iface.setCode("orders_api.api.BC-2");
        iface.setName("Orders API");
        matched.setInterfaceObj(iface);
        MatchedArchOperation.ProductRef product = new MatchedArchOperation.ProductRef();
        product.setAlias(productCode);
        product.setName("Заказы");
        matched.setProduct(product);
        return matched;
    }

    private StageContext context(String branch) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("name", "Онлайн-заказ");
        payload.put("projectCode", "PRJ-1");
        return new StageContext(77L, "usecase", "beeatlas-ui", branch, payload);
    }
}
