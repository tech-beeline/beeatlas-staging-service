package ru.beeline.staging.pipeline.publisher;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.beeline.staging.client.ArchitectureProductsClient;
import ru.beeline.staging.client.ArchitectureProductsClient.FdmProductsClientException;
import ru.beeline.staging.client.ArchitectureProductsClient.RelationsPublishResult;
import ru.beeline.staging.client.CapabilityServiceClient;
import ru.beeline.staging.domain.RawDataRef;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.RawDataRefRepository;
import ru.beeline.staging.service.ArtifactNoticeService;
import ru.beeline.staging.service.RunBranchResolver;

import java.util.List;
import java.util.Map;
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

class StructurizrArchitecturePublisherTest {

    private static final long RAW_DATA_REF_ID = 15L;
    private static final long RUN_ID = 77L;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private RawDataRefRepository rawDataRefRepository;
    private RunBranchResolver runBranchResolver;
    private ArchitectureProductsClient productsClient;
    private CapabilityServiceClient capabilityClient;
    private ArtifactNoticeService noticeService;
    private StructurizrArchitecturePublisher publisher;

    @BeforeEach
    void setUp() {
        rawDataRefRepository = mock(RawDataRefRepository.class);
        PipelineRunRepository pipelineRunRepository = mock(PipelineRunRepository.class);
        runBranchResolver = mock(RunBranchResolver.class);
        productsClient = mock(ArchitectureProductsClient.class);
        capabilityClient = mock(CapabilityServiceClient.class);
        noticeService = mock(ArtifactNoticeService.class);
        publisher = new StructurizrArchitecturePublisher(rawDataRefRepository, pipelineRunRepository,
                runBranchResolver, productsClient, capabilityClient, noticeService, objectMapper);

        when(pipelineRunRepository.findById(RUN_ID)).thenReturn(Optional.empty());
        when(runBranchResolver.resolve(RUN_ID)).thenReturn("design");
        when(productsClient.putProductRelations(anyString(), anyString(), any()))
                .thenReturn(new RelationsPublishResult(200, null));
    }

    private void givenSnapshot(String snapshotJson) {
        RawDataRef ref = new RawDataRef();
        ref.setCanonicalSnapshotJson(snapshotJson);
        when(rawDataRefRepository.findById(RAW_DATA_REF_ID)).thenReturn(Optional.of(ref));
    }

    private static final String FULL_SNAPSHOT = """
            {
              "product": { "uid": "MAPIC", "name": "Mapic" },
              "containers": [
                { "code": "app.MAPIC", "name": "App", "extUid": "12",
                  "interfaces": [
                    { "code": "orders-api.app.MAPIC", "name": "Orders API", "protocol": "rest",
                      "specification": "https://specs.example/orders.yaml", "capabilityCode": "MAPIC.checkout",
                      "extUid": "34",
                      "methods": [
                        { "name": "GET /orders", "rps": 100, "latency": 10, "errorRate": 0.5,
                          "capabilityCode": "MAPIC.checkout" } ] } ] }
              ],
              "capabilities": [
                { "code": "checkout", "name": "Оформление заказа", "description": "Оформление заказа",
                  "author": "architect", "owner": "architect", "status": "Approved",
                  "parents": ["ORDERING"], "version": "1.0", "extUid": "56" }
              ],
              "technologies": [ { "id": 18, "label": "Java" } ]
            }
            """;

    @Test
    @DisplayName("process_code в теле PUT relations отрезает хвост после первой точки")
    @SuppressWarnings("unchecked")
    void bodyCodesAreShortened() throws Exception {
        givenSnapshot(FULL_SNAPSHOT);

        Map<String, Object> summary = publisher.publish("MAPIC", "structurizr-architecture", RAW_DATA_REF_ID, RUN_ID);

        ArgumentCaptor<Object> bodyCaptor = ArgumentCaptor.forClass(Object.class);
        verify(productsClient).putProductRelations(eq("MAPIC"), eq("design"), bodyCaptor.capture());
        List<Map<String, Object>> containers = (List<Map<String, Object>>) bodyCaptor.getValue();
        assertThat(containers).hasSize(1);
        Map<String, Object> container = containers.get(0);
        assertThat(container.get("code")).isEqualTo("app");
        Map<String, Object> iface = ((List<Map<String, Object>>) container.get("interfaces")).get(0);
        assertThat(iface.get("code")).isEqualTo("orders-api");
        assertThat(iface.get("capabilityCode")).isEqualTo("MAPIC.checkout");
        Map<String, Object> ifaceSla = (Map<String, Object>) iface.get("sla");
        assertThat(ifaceSla.keySet()).containsExactly("rps", "latency", "error_rate");
        assertThat(ifaceSla.values()).containsOnlyNulls();
        assertThat(summary.get("published")).isEqualTo(true);
    }

    @Test
    @DisplayName("Метод тела: parameters пустые, type и returnType — пустые строки, sla из снимка")
    @SuppressWarnings("unchecked")
    void methodBodyDefaults() throws Exception {
        givenSnapshot(FULL_SNAPSHOT);
        publisher.publish("MAPIC", "structurizr-architecture", RAW_DATA_REF_ID, RUN_ID);

        ArgumentCaptor<Object> bodyCaptor = ArgumentCaptor.forClass(Object.class);
        verify(productsClient).putProductRelations(anyString(), anyString(), bodyCaptor.capture());
        List<Map<String, Object>> containers = (List<Map<String, Object>>) bodyCaptor.getValue();
        Map<String, Object> method = ((List<Map<String, Object>>) ((List<Map<String, Object>>) containers.get(0)
                .get("interfaces")).get(0).get("methods")).get(0);
        assertThat(method.get("name")).isEqualTo("GET /orders");
        assertThat(method.get("parameters")).isEqualTo(List.of());
        assertThat(method.get("returnType")).isEqualTo("");
        assertThat(method.get("type")).isEqualTo("");
        assertThat((Map<String, Object>) method.get("sla"))
                .containsEntry("rps", 100.0).containsEntry("latency", 10.0).containsEntry("error_rate", 0.5);
    }

    @Test
    @DisplayName("Пустой снимок контейнеров даёт PUT с телом []")
    void emptyContainersPublishEmptyArray() throws Exception {
        givenSnapshot("{\"product\":{\"uid\":\"MAPIC\"},\"containers\":[],\"capabilities\":[],\"technologies\":[]}");

        Map<String, Object> summary = publisher.publish("MAPIC", "structurizr-architecture", RAW_DATA_REF_ID, RUN_ID);

        ArgumentCaptor<Object> bodyCaptor = ArgumentCaptor.forClass(Object.class);
        verify(productsClient).putProductRelations(eq("MAPIC"), eq("design"), bodyCaptor.capture());
        assertThat((List<?>) bodyCaptor.getValue()).isEmpty();
        assertThat(summary.get("published")).isEqualTo(true);
    }

    @Test
    @DisplayName("207 не роняет publisher и не отменяет PUT технических возможностей")
    void multiStatusKeepsPublishing() throws Exception {
        givenSnapshot(FULL_SNAPSHOT);
        when(productsClient.putProductRelations(anyString(), anyString(), any()))
                .thenReturn(new RelationsPublishResult(207,
                        objectMapper.readTree("{\"errorEntity\":{\"errors\":[\"dup code\"]}}")));

        Map<String, Object> summary = publisher.publish("MAPIC", "structurizr-architecture", RAW_DATA_REF_ID, RUN_ID);

        assertThat(summary.get("published")).isEqualTo(true);
        verify(capabilityClient).putTechCapability(any());
        verify(productsClient).postProductTechRelation(18L, "MAPIC");
        verify(noticeService).saveNoticeInNewTransaction(eq(RAW_DATA_REF_ID),
                org.mockito.ArgumentMatchers.argThat(notice ->
                        StructurizrArchitecturePublisher.NOTICE_PUBLISH_PARTIAL.equals(notice.code())
                                && "warning".equals(notice.level())));
    }

    @Test
    @DisplayName("PUT технической возможности подставляет префикс мнемоники и targetSystemCode")
    @SuppressWarnings("unchecked")
    void techCapabilityCodePrefixed() throws Exception {
        givenSnapshot(FULL_SNAPSHOT);
        publisher.publish("MAPIC", "structurizr-architecture", RAW_DATA_REF_ID, RUN_ID);

        ArgumentCaptor<Map<String, Object>> bodyCaptor = ArgumentCaptor.forClass(Map.class);
        verify(capabilityClient).putTechCapability(bodyCaptor.capture());
        Map<String, Object> body = bodyCaptor.getValue();
        assertThat(body.get("code")).isEqualTo("MAPIC.checkout");
        assertThat(body.get("targetSystemCode")).isEqualTo("MAPIC");
        assertThat(body.get("parents")).isEqualTo(List.of("ORDERING"));
        assertThat(body).doesNotContainKeys("version", "goalFrom", "goalTo");
    }

    @Test
    @DisplayName("4xx на PUT relations роняет стадию до вызовов capability и технологий")
    void clientErrorStopsBeforeCapabilities() {
        givenSnapshot(FULL_SNAPSHOT);
        when(productsClient.putProductRelations(anyString(), anyString(), any()))
                .thenThrow(new FdmProductsClientException("404", 404, "{\"message\":\"нет продукта\"}", null));

        assertThatThrownBy(() -> publisher.publish("MAPIC", "structurizr-architecture", RAW_DATA_REF_ID, RUN_ID))
                .isInstanceOf(FdmProductsClientException.class);

        verify(capabilityClient, never()).putTechCapability(any());
        verify(productsClient, never()).postProductTechRelation(anyLong(), anyString());
        verify(noticeService).saveNoticeInNewTransaction(eq(RAW_DATA_REF_ID),
                org.mockito.ArgumentMatchers.argThat(notice ->
                        StructurizrArchitecturePublisher.NOTICE_PUBLISH_FAILED.equals(notice.code())
                                && "error".equals(notice.level())));
    }

    @Test
    @DisplayName("processCode: сегмент до первой точки, строка без точки — целиком")
    void processCodeShortens() {
        assertThat(StructurizrArchitecturePublisher.processCode("app.MAPIC")).isEqualTo("app");
        assertThat(StructurizrArchitecturePublisher.processCode("orders-api.app.MAPIC")).isEqualTo("orders-api");
        assertThat(StructurizrArchitecturePublisher.processCode("plain")).isEqualTo("plain");
    }
}
