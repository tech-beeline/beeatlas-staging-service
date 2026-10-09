package ru.beeline.staging.pipeline.publisher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertRequest;
import ru.beeline.staging.dto.usecase.UseCaseDraft;
import ru.beeline.staging.pipeline.manual.UseCaseReviewFixture;
import ru.beeline.staging.repository.UseCaseCanonicalRepository.StepRow;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UseCasePublishRequestMapperTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final UseCasePublishRequestMapper mapper = new UseCasePublishRequestMapper(objectMapper);

    @Test
    @DisplayName("projectId — часть artifact_uid до первой точки")
    void takesTheProjectIdFromTheArtifactUid() {
        assertThat(UseCasePublishRequestMapper.projectIdOf("15.UC-PAY")).isEqualTo(15);
        assertThat(UseCasePublishRequestMapper.projectIdOf("7.a1b2.c3")).isEqualTo(7);
    }

    @Test
    @DisplayName("artifact_uid без id проекта в начале — ошибка с понятной причиной")
    void rejectsAnArtifactUidWithoutAProjectId() {
        assertThatThrownBy(() -> UseCasePublishRequestMapper.projectIdOf("UC-PAY"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("artifact_uid=UC-PAY не начинается с id проекта: ожидается <projectId>.<uid>");
        assertThatThrownBy(() -> UseCasePublishRequestMapper.projectIdOf("0.UC-PAY"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> UseCasePublishRequestMapper.projectIdOf("abc.UC-PAY"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Карточка use case: uid — artifact_uid, имя и BI step из версии UseCase")
    void mapsTheUseCaseCard() {
        ProjectUseCaseUpsertRequest request = map();

        assertThat(request.useCase().uid()).isEqualTo("UC-PAY");
        assertThat(request.useCase().name()).isEqualTo("Оплата заказа");
        assertThat(request.useCase().biStepCode()).isEqualTo("BI-12");
    }

    @Test
    @DisplayName("Сопоставленная операция — продукт, интерфейс, тип, path и connectionOperationId")
    void mapsAMatchedOperation() {
        ProjectUseCaseUpsertRequest.ReqOperation payments = operation("O-01");

        assertThat(payments.product()).isEqualTo("BC-2");
        assertThat(payments.productPlanned()).isNull();
        assertThat(payments.interfaceCode()).isEqualTo("5f1c2a90");
        assertThat(payments.name()).isEqualTo("/api/v1/payments");
        assertThat(payments.type()).isEqualTo("POST");
        assertThat(payments.isPlanned()).isFalse();
        assertThat(payments.connectionOperationId()).isEqualTo(123);
    }

    @Test
    @DisplayName("Несопоставленная операция с продуктом — без connectionOperationId, не плановая")
    void mapsAnUnmappedOperationWithAProduct() {
        ProjectUseCaseUpsertRequest.ReqOperation refunds = operation("O-02");

        assertThat(refunds.product()).isEqualTo("BC-2");
        assertThat(refunds.interfaceCode()).isEqualTo("8d0e77b1");
        assertThat(refunds.connectionOperationId()).isNull();
        assertThat(refunds.isPlanned()).isFalse();
    }

    @Test
    @DisplayName("Продукт не сопоставлен и не выбран — productPlanned = алиас участника, операция плановая")
    void mapsAnOperationWithoutAProductAsPlanned() {
        ProjectUseCaseUpsertRequest.ReqOperation notify = operation("O-03");

        assertThat(notify.product()).isNull();
        assertThat(notify.productPlanned()).isEqualTo("crm");
        assertThat(notify.interfaceCode()).isNull();
        assertThat(notify.name()).isEqualTo("/api/v1/clients/notify");
        assertThat(notify.type()).isEqualTo("POST");
        assertThat(notify.isPlanned()).isTrue();
        assertThat(notify.connectionOperationId()).isNull();
    }

    @Test
    @DisplayName("Плановая операция — isPlanned без привязки")
    void mapsAPlannedOperation() {
        ProjectUseCaseUpsertRequest.ReqOperation receipt = operation("O-04");

        assertThat(receipt.product()).isEqualTo("BC-2");
        assertThat(receipt.isPlanned()).isTrue();
        assertThat(receipt.connectionOperationId()).isNull();
    }

    @Test
    @DisplayName("Шаги ссылаются на операции по guid; вызывающая операция — operationGuid, порядок — seq")
    void mapsTheSteps() {
        ProjectUseCaseUpsertRequest request = map();

        assertThat(request.useCaseCall())
                .extracting(ProjectUseCaseUpsertRequest.Call::operationGuid,
                        ProjectUseCaseUpsertRequest.Call::relatedOperationGuid,
                        ProjectUseCaseUpsertRequest.Call::order)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(null, "O-01", 1),
                        org.assertj.core.groups.Tuple.tuple(null, "O-02", 2),
                        org.assertj.core.groups.Tuple.tuple("O-02", "O-03", 3),
                        org.assertj.core.groups.Tuple.tuple(null, "O-01", 4),
                        org.assertj.core.groups.Tuple.tuple(null, "O-04", 5));
    }

    @Test
    @DisplayName("Пустые поля не попадают в тело: нет ключа connectionOperationId, operationGuid, productPlanned")
    void omitsEmptyKeys() throws Exception {
        JsonNode body = objectMapper.valueToTree(map());

        JsonNode refunds = body.path("reqOperations").get(1);
        assertThat(refunds.has("connectionOperationId")).isFalse();
        assertThat(refunds.has("productPlanned")).isFalse();
        assertThat(body.path("reqOperations").get(0).path("connectionOperationId").asInt()).isEqualTo(123);
        assertThat(body.path("useCaseCall").get(0).has("operationGuid")).isFalse();
        assertThat(body.path("useCase").has("description")).isFalse();
    }

    @Test
    @DisplayName("exists_unspecified с продуктом — продукт и интерфейс, не плановая, без привязки")
    void mapsAnExistingUnspecifiedOperationWithAProduct() {
        ProjectUseCaseUpsertRequest.ReqOperation refunds = operation(withStep(new StepRow(891L, "P-02",
                "POST /api/v1/refunds", 2, "main", "exists_unspecified", "action", "{}", 4570L, "/api/v1/refunds",
                "POST", null, null, "8d0e77b1", "BC-2", "BC-2", "POST /api/v1/refunds", "Payments"), 1), "O-02");

        assertThat(refunds.product()).isEqualTo("BC-2");
        assertThat(refunds.interfaceCode()).isEqualTo("8d0e77b1");
        assertThat(refunds.isPlanned()).isFalse();
        assertThat(refunds.connectionOperationId()).isNull();
    }

    @Test
    @DisplayName("exists_unspecified без продукта — productPlanned = алиас участника, но не плановая")
    void mapsAnExistingUnspecifiedOperationWithoutAProduct() {
        ProjectUseCaseUpsertRequest.ReqOperation notify = operation(withCrmStep("exists_unspecified", "{}"), "O-03");

        assertThat(notify.product()).isNull();
        assertThat(notify.productPlanned()).isEqualTo("crm");
        assertThat(notify.isPlanned()).isFalse();
        assertThat(notify.connectionOperationId()).isNull();
    }

    @Test
    @DisplayName("not_a_call к участнику из CMDB — шаг остаётся с продуктом участника, без интерфейса, не плановая")
    void mapsANonCall() {
        ProjectUseCaseUpsertRequest request = map(withStep(new StepRow(891L, "P-02", "POST /api/v1/refunds", 2,
                "main", "not_a_call", "action", "{}", 4570L, "/api/v1/refunds", "POST", null, null, "8d0e77b1",
                "BC-2", "BC-2", "POST /api/v1/refunds", "Payments"), 1));
        ProjectUseCaseUpsertRequest.ReqOperation refunds = operation(request, "O-02");

        assertThat(refunds.product()).isEqualTo("BC-2");
        assertThat(refunds.productPlanned()).isNull();
        assertThat(refunds.interfaceCode()).isNull();
        assertThat(refunds.isPlanned()).isFalse();
        assertThat(refunds.connectionOperationId()).isNull();
        assertThat(request.useCaseCall()).extracting(ProjectUseCaseUpsertRequest.Call::relatedOperationGuid)
                .contains("O-02");
    }

    @Test
    @DisplayName("not_a_call к участнику вне CMDB — productPlanned = алиас участника, не плановая")
    void mapsANonCallToAnUnresolvedParticipant() {
        ProjectUseCaseUpsertRequest.ReqOperation notify = operation(withCrmStep("not_a_call", "{}"), "O-03");

        assertThat(notify.product()).isNull();
        assertThat(notify.productPlanned()).isEqualTo("crm");
        assertThat(notify.interfaceCode()).isNull();
        assertThat(notify.isPlanned()).isFalse();
    }

    @Test
    @DisplayName("Участник из CMDB без версии операции — productPlanned = продукт участника, а не алиас PlantUML")
    void takesThePlannedProductFromTheResolvedParticipant() {
        ProjectUseCaseUpsertRequest.ReqOperation refunds = operation(withStep(new StepRow(891L, "P-02",
                "POST /api/v1/refunds", 2, "main", null, "action", "{}", null, null, null, null, null, null, null,
                null, null, null), 1), "O-02");

        assertThat(refunds.product()).isNull();
        assertThat(refunds.productPlanned()).isEqualTo("BC-2");
    }

    @Test
    @DisplayName("develop — продукт и код интерфейса из решения, плановая, требования в descriptionOperation")
    void mapsADevelopDecision() {
        ProjectUseCaseUpsertRequest.ReqOperation notify = operation(withStep(new StepRow(892L, "P-03",
                "POST /api/v1/clients/notify", 3, "main", "planned", "action",
                "{\"requirements\":\"Принимает id абонента\",\"interface_name\":\"Сервис бонусов\",\"protocol\":\"REST\"}",
                4600L, "/api/v1/clients/notify", "POST", null, null, "loyalty_api.loyalty.loy", "beeatlas",
                "beeatlas", "Сервис бонусов", "BeeAtlas"), 2), "O-03");

        assertThat(notify.product()).isEqualTo("beeatlas");
        assertThat(notify.productPlanned()).isNull();
        assertThat(notify.interfaceCode()).isEqualTo("loyalty_api.loyalty.loy");
        assertThat(notify.isPlanned()).isTrue();
        assertThat(notify.descriptionOperation()).isEqualTo("Принимает id абонента");
    }

    @Test
    @DisplayName("Плановая операция без требований — descriptionOperation пустой")
    void leavesTheDescriptionEmptyWithoutRequirements() {
        assertThat(operation("O-04").descriptionOperation()).isNull();
    }

    @Test
    @DisplayName("Операция без path — name целиком из описания шага, тип без глагола — UNKNOWN")
    void takesTheNameFromTheStepDescriptionWhenThePathIsBlank() {
        ProjectUseCaseUpsertRequest request = mapper.map(draftWithBlankRefunds(null),
                UseCaseReviewFixture.version(), withStep(new StepRow(891L, "P-02",
                        "Пользователь закрывает форму возврата", 2, "main", "not_a_call", "action", "{}", null,
                        null, null, null, null, null, null, null, null, null), 1));
        ProjectUseCaseUpsertRequest.ReqOperation refunds = operation(request, "O-02");

        assertThat(refunds.name()).isEqualTo("Пользователь закрывает форму возврата");
        assertThat(refunds.type()).isEqualTo("UNKNOWN");
    }

    @Test
    @DisplayName("Нет ни path, ни описания шага — name = guid операции")
    void takesTheGuidAsTheNameWithoutPathAndDescription() {
        ProjectUseCaseUpsertRequest request = mapper.map(draftWithBlankRefunds(" "),
                UseCaseReviewFixture.version(), withStep(new StepRow(891L, "P-02", " ", 2, "main",
                        "not_a_call", "action", "{}", null, null, null, null, null, null, null, null, null, null),
                        1));

        assertThat(operation(request, "O-02").name()).isEqualTo("O-02");
    }

    private static UseCaseDraft draftWithBlankRefunds(String type) {
        UseCaseDraft draft = UseCaseReviewFixture.draft();
        List<UseCaseDraft.Operation> operations = draft.operations().stream()
                .map(operation -> "O-02".equals(operation.operationId())
                        ? new UseCaseDraft.Operation("O-02", "pay", type, "", true, null, null, null,
                        operation.match(), operation.reason(), operation.partIds(), null)
                        : operation)
                .toList();
        return new UseCaseDraft(draft.usecase(), draft.participants(), operations, draft.steps());
    }

    private static List<StepRow> withCrmStep(String callStatus, String jsonData) {
        return withStep(new StepRow(892L, "P-03", "POST /api/v1/clients/notify", 3, "main", callStatus, "action",
                jsonData, null, null, null, null, null, null, null, null, null, null), 2);
    }

    private static List<StepRow> withStep(StepRow step, int index) {
        List<StepRow> steps = new ArrayList<>(UseCaseReviewFixture.steps());
        steps.set(index, step);
        return steps;
    }

    private ProjectUseCaseUpsertRequest.ReqOperation operation(List<StepRow> steps, String guid) {
        return operation(map(steps), guid);
    }

    private static ProjectUseCaseUpsertRequest.ReqOperation operation(ProjectUseCaseUpsertRequest request,
                                                                      String guid) {
        return request.reqOperations().stream()
                .filter(operation -> guid.equals(operation.guid()))
                .findFirst()
                .orElseThrow();
    }

    private ProjectUseCaseUpsertRequest map(List<StepRow> steps) {
        return mapper.map(UseCaseReviewFixture.draft(), UseCaseReviewFixture.version(), steps);
    }

    private ProjectUseCaseUpsertRequest map() {
        return mapper.map(UseCaseReviewFixture.draft(), UseCaseReviewFixture.version(), UseCaseReviewFixture.steps());
    }

    private ProjectUseCaseUpsertRequest.ReqOperation operation(String guid) {
        return map().reqOperations().stream()
                .filter(operation -> guid.equals(operation.guid()))
                .findFirst()
                .orElseThrow();
    }
}
