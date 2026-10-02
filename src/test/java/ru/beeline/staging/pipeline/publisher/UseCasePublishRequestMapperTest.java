package ru.beeline.staging.pipeline.publisher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertRequest;
import ru.beeline.staging.pipeline.manual.UseCaseReviewFixture;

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
