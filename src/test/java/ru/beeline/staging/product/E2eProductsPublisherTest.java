package ru.beeline.staging.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import ru.beeline.staging.client.E2eProductsClient;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.product.dto.e2e.E2eV2PublishRequest;
import ru.beeline.staging.service.ArtifactNoticeService;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class E2eProductsPublisherTest {

    private static final String UID = "auto_test_plantuml_src_92302";
    private static final long REF_ID = 777L;
    private static final long RUN_ID = 1646875L;
    private static final String SCENARIO_JSON = """
            {"e2e":{"uid":"E2E-001","name":"Scenario","bi_step_code":null},"operation_relations":[]}
            """;
    private static final String MAPPED_SCENARIO_JSON = """
            {"e2e":{"uid":"E2E-001","name":"Scenario","bi_step_code":"BI-12"},
             "operations":[{"uid":"op-1","connection_operation_id":38310,"connection_interface_id":3647}],
             "operation_relations":[{"related_operation_uid":"op-1","stereotype":"call"}]}
            """;

    private ActualE2eScenarioRepository actualE2eScenarioRepository;
    private E2eV2PublishRequestMapper mapper;
    private E2eProductsClient e2eProductsClient;
    private ArtifactNoticeService artifactNoticeService;
    private E2eProductsPublisher publisher;

    @BeforeEach
    void setUp() {
        actualE2eScenarioRepository = mock(ActualE2eScenarioRepository.class);
        mapper = mock(E2eV2PublishRequestMapper.class);
        e2eProductsClient = mock(E2eProductsClient.class);
        artifactNoticeService = mock(ArtifactNoticeService.class);
        when(mapper.map(any())).thenReturn(new E2eV2PublishRequest());
        publisher = new E2eProductsPublisher(actualE2eScenarioRepository, mapper, e2eProductsClient,
                artifactNoticeService, new ObjectMapper());
    }

    @Test
    @DisplayName("Актуальное состояние ищется по типу артефакта, plantuml публикуется с source=PLANTUML")
    void publishesPlantUmlScenarioWithItsOwnSource() {
        when(actualE2eScenarioRepository.fetchActualScenarioRaw(UID, "e2e-plantuml")).thenReturn(SCENARIO_JSON);

        publisher.publish(UID, "e2e-plantuml", REF_ID, RUN_ID);

        verify(e2eProductsClient).upsertE2e(any(), eq(REF_ID), eq(RUN_ID), eq("PLANTUML"));
        verify(artifactNoticeService, never()).saveNoticeInNewTransaction(anyLong(), any());
    }

    @Test
    @DisplayName("Поток e2e-sequence остаётся на source=SPARX")
    void keepsSparxSourceForSequenceFlow() {
        when(actualE2eScenarioRepository.fetchActualScenarioRaw(UID, "e2e-sequence")).thenReturn(SCENARIO_JSON);

        publisher.publish(UID, "e2e-sequence", REF_ID, RUN_ID);

        verify(e2eProductsClient).upsertE2e(any(), eq(REF_ID), eq(RUN_ID), eq("SPARX"));
    }

    @ParameterizedTest
    @CsvSource({"e2e-plantuml, PLANTUML", "e2e-sequence, SPARX"})
    @DisplayName("Сценарий с шагом BI и сопоставленными вызовами публикуется только в fdm-products, без замечаний")
    void publishesOnlyToFdmProducts(String artifactType, String source) {
        when(actualE2eScenarioRepository.fetchActualScenarioRaw(UID, artifactType)).thenReturn(MAPPED_SCENARIO_JSON);

        publisher.publish(UID, artifactType, REF_ID, RUN_ID);

        verify(e2eProductsClient).upsertE2e(any(), eq(REF_ID), eq(RUN_ID), eq(source));
        verify(artifactNoticeService, never()).saveNoticeInNewTransaction(anyLong(), any());
    }

    @Test
    @DisplayName("Связи шага BI в cx-backend не обновляются: CJ показывает реализации из e2e и use-case")
    void doesNotDependOnCxBackend() {
        assertThat(Arrays.stream(E2eProductsPublisher.class.getDeclaredFields())
                .map(field -> field.getType().getSimpleName()))
                .noneMatch(type -> type.startsWith("Cx"));
    }

    @Test
    @DisplayName("structurizr-sequence: каждый сценарий ref уходит в POST /api/v2/e2e с source=STRUCTURIZR и владельцем")
    void publishesEveryStructurizrScenarioWithOwner() {
        E2eProductsPublisher realMapperPublisher = new E2eProductsPublisher(actualE2eScenarioRepository,
                new E2eV2PublishRequestMapper(), e2eProductsClient, artifactNoticeService, new ObjectMapper());
        when(actualE2eScenarioRepository.fetchActualScenariosByViewRaw("CHECKOUT", "structurizr-sequence"))
                .thenReturn(java.util.List.of(
                        "{\"e2e\":{\"uid\":\"checkout\",\"name\":\"Оформление\"},\"operation_relations\":[]}",
                        "{\"e2e\":{\"uid\":\"pay-only\",\"name\":\"pay-only\"},\"operation_relations\":[]}"));

        realMapperPublisher.publish("CHECKOUT", "structurizr-sequence", REF_ID, RUN_ID);

        ArgumentCaptor<E2eV2PublishRequest> requests = ArgumentCaptor.forClass(E2eV2PublishRequest.class);
        verify(e2eProductsClient, org.mockito.Mockito.times(2))
                .upsertE2e(requests.capture(), eq(REF_ID), eq(RUN_ID), eq("STRUCTURIZR"));
        assertThat(requests.getAllValues()).extracting(r -> r.getE2e().getUid()).containsExactly("checkout", "pay-only");
        assertThat(requests.getAllValues()).extracting(r -> r.getE2e().getProductAlias())
                .containsOnly("CHECKOUT");
        verify(actualE2eScenarioRepository, never()).fetchActualScenarioRaw(anyString(), anyString());
    }

    @Test
    @DisplayName("Неизвестный владелец: 404 fdm-products роняет publisher и фиксируется замечанием")
    void failsPublisherOnUnknownOwner() {
        when(actualE2eScenarioRepository.fetchActualScenariosByViewRaw("CHECKOUT", "structurizr-sequence"))
                .thenReturn(java.util.List.of("{\"e2e\":{\"uid\":\"checkout\"},\"operation_relations\":[]}"));
        when(e2eProductsClient.upsertE2e(any(), anyLong(), anyLong(), anyString()))
                .thenThrow(new IllegalStateException("fdm-products rejected e2e publish request: status=404"));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> publisher.publish("CHECKOUT", "structurizr-sequence", REF_ID, RUN_ID))
                .isInstanceOf(IllegalStateException.class);
        ArgumentCaptor<ArtifactNotice> notice = ArgumentCaptor.forClass(ArtifactNotice.class);
        verify(artifactNoticeService).saveNoticeInNewTransaction(eq(REF_ID), notice.capture());
        assertThat(notice.getValue().code()).isEqualTo("publish.failed");
    }

    @Test
    @DisplayName("e2e-plantuml по-прежнему публикует один сценарий и не передаёт владельца")
    void plantUmlStillPublishesSingleScenarioWithoutOwner() throws Exception {
        E2eProductsPublisher realMapperPublisher = new E2eProductsPublisher(actualE2eScenarioRepository,
                new E2eV2PublishRequestMapper(), e2eProductsClient, artifactNoticeService, new ObjectMapper());
        when(actualE2eScenarioRepository.fetchActualScenarioRaw(UID, "e2e-plantuml")).thenReturn(SCENARIO_JSON);

        realMapperPublisher.publish(UID, "e2e-plantuml", REF_ID, RUN_ID);

        ArgumentCaptor<E2eV2PublishRequest> request = ArgumentCaptor.forClass(E2eV2PublishRequest.class);
        verify(e2eProductsClient).upsertE2e(request.capture(), eq(REF_ID), eq(RUN_ID), eq("PLANTUML"));
        assertThat(new ObjectMapper().writeValueAsString(request.getValue())).doesNotContain("productAlias");
        verify(actualE2eScenarioRepository, never()).fetchActualScenariosByViewRaw(anyString(), anyString());
    }

    @Test
    @DisplayName("Отсутствие актуального состояния фиксируется замечанием publish.skipped, а не тихим выходом")
    void recordsNoticeWhenNothingToPublish() {
        when(actualE2eScenarioRepository.fetchActualScenarioRaw(anyString(), anyString())).thenReturn(null);

        publisher.publish(UID, "e2e-plantuml", REF_ID, RUN_ID);

        verify(e2eProductsClient, never()).upsertE2e(any(), anyLong(), anyLong(), anyString());
        ArgumentCaptor<ArtifactNotice> notice = ArgumentCaptor.forClass(ArtifactNotice.class);
        verify(artifactNoticeService).saveNoticeInNewTransaction(eq(REF_ID), notice.capture());
        assertThat(notice.getValue().code()).isEqualTo("publish.skipped");
        assertThat(notice.getValue().level()).isEqualTo("warning");
        assertThat(notice.getValue().details()).contains("e2e-plantuml");
    }
}
