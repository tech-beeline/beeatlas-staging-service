package ru.beeline.staging.pipeline.transformer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.beeline.staging.client.ProductServiceClient;
import ru.beeline.staging.dto.e2e.StructurizrSequencePauseContext;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.product.dto.search.MatchedArchOperation;
import ru.beeline.staging.product.dto.search.OperationMatchCandidate;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StructurizrDynamicViewDecomposerTest {

    private static final String WORKSPACE = """
            {
              "model": {
                "properties": {"workspace_cmdb": "CHECKOUT"},
                "people": [
                  {"id": "1", "name": "Покупатель", "relationships": [
                    {"id": "r1", "sourceId": "1", "destinationId": "3", "description": "GET /api/v1/cart"}
                  ]}
                ],
                "softwareSystems": [
                  {"id": "2", "name": "Checkout", "properties": {"cmdb": "CHECKOUT"},
                   "containers": [
                     {"id": "3", "name": "Checkout API", "properties": {"external_name": "checkout-api"},
                      "components": [
                        {"id": "4", "type": "api", "name": "Cart REST",
                         "properties": {"external_name": "cart-rest", "protocol": "REST",
                                        "GET /api/v1/cart": "RPS=100;LATENCY=50;ERROR_RATE=0.1"}}
                      ],
                      "relationships": [
                        {"id": "r2", "sourceId": "3", "destinationId": "6", "description": "POST /api/v1/pay"},
                        {"id": "r3", "sourceId": "3", "destinationId": "7", "description": "GET /legacy"}
                      ]}
                   ]},
                  {"id": "5", "name": "Payments", "properties": {"cmdb": "PAY"},
                   "containers": [
                     {"id": "6", "name": "Pay API", "properties": {"external_name": "pay-api"}}
                   ]},
                  {"id": "7", "name": "Legacy без cmdb"}
                ]
              },
              "views": {
                "dynamicViews": [
                  {"key": "other", "elementId": "5", "relationships": []},
                  {"key": "checkout", "description": "Оформление заказа", "elementId": "2",
                   "relationships": [{"id": "r2", "order": "2"}, {"id": "r1", "order": "1"},
                                     {"id": "r1", "order": "3", "response": true}]},
                  {"key": "pay-only", "description": "", "elementId": "2",
                   "relationships": [{"id": "r2", "order": "1"}, {"id": "r3", "order": "2"}]}
                ]
              }
            }
            """;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ProductServiceClient productServiceClient;
    private StructurizrDynamicViewDecomposer decomposer;

    @BeforeEach
    void setUp() {
        productServiceClient = mock(ProductServiceClient.class);
        decomposer = new StructurizrDynamicViewDecomposer(productServiceClient, objectMapper);
    }

    @Test
    @DisplayName("Две dynamic view целевой системы дают два e2e_scenario: uid — key, name — description или key")
    void buildsOneScenarioPerDynamicView() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of());

        StructurizrDynamicViewDecomposer.Result result = decomposer.decompose(workspace(), "CHECKOUT", 42L);

        List<E2ESequenceSnapshot> scenarios = result.snapshot().getScenarios();
        assertThat(scenarios).extracting(s -> s.getE2eScenario().getUid()).containsExactly("checkout", "pay-only");
        assertThat(scenarios).extracting(s -> s.getE2eScenario().getExtUid()).containsExactly("checkout", "pay-only");
        assertThat(scenarios).extracting(s -> s.getE2eScenario().getName())
                .containsExactly("Оформление заказа", "pay-only");
        assertThat(scenarios.get(0).getE2eScenario().getContext()).isEqualTo("/views/dynamicViews/1");
    }

    @Test
    @DisplayName("Шаги диаграммы: корень без вызывающего, дальше вызывающий и вызываемый; ответы пропускаются")
    void buildsCallTreeOfTheDiagram() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of());

        E2ESequenceSnapshot checkout = decomposer.decompose(workspace(), "CHECKOUT", 42L)
                .snapshot().getScenarios().get(0);

        Map<String, E2ESequenceSnapshot.OperationDraft> byName = checkout.getOperations().stream()
                .collect(Collectors.toMap(E2ESequenceSnapshot.OperationDraft::getName, Function.identity()));
        assertThat(byName).containsOnlyKeys("/api/v1/cart", "/api/v1/pay");
        String cart = byName.get("/api/v1/cart").getExtUid();
        String pay = byName.get("/api/v1/pay").getExtUid();

        assertThat(checkout.getOperationRelations()).hasSize(2);
        E2ESequenceSnapshot.OperationRelationDraft root = checkout.getOperationRelations().get(0);
        assertThat(root.getCallerOperationExtUid()).isNull();
        assertThat(root.getCalleeOperationExtUid()).isEqualTo(cart);
        assertThat(root.getCallOrder()).isZero();
        assertThat(root.getContext()).isEqualTo("/views/dynamicViews/1/relationships/1");
        E2ESequenceSnapshot.OperationRelationDraft child = checkout.getOperationRelations().get(1);
        assertThat(child.getCallerOperationExtUid()).isEqualTo(cart);
        assertThat(child.getCalleeOperationExtUid()).isEqualTo(pay);
        assertThat(child.getCallOrder()).isZero();
    }

    @Test
    @DisplayName("Снимок диаграммы содержит только продукты, контейнеры, интерфейсы и методы её вызовов")
    void keepsOnlyEntitiesOfTheDiagramCalls() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of());

        List<E2ESequenceSnapshot> scenarios = decomposer.decompose(workspace(), "CHECKOUT", 42L)
                .snapshot().getScenarios();

        E2ESequenceSnapshot checkout = scenarios.get(0);
        assertThat(checkout.getProducts()).extracting(E2ESequenceSnapshot.ProductDraft::getUid)
                .containsExactly("CHECKOUT", "PAY");
        assertThat(checkout.getContainers()).extracting(E2ESequenceSnapshot.ContainerDraft::getUid)
                .containsExactly("checkout-api", "pay-api");
        E2ESequenceSnapshot.InterfaceDraft cartRest = checkout.getInterfaces().get(0);
        assertThat(cartRest.getExtUid()).isEqualTo("cart-rest");
        assertThat(cartRest.getUid()).isEqualTo("cart-rest.checkout-api");
        assertThat(cartRest.getProtocol()).isEqualTo("REST");
        E2ESequenceSnapshot.OperationDraft cart = checkout.getOperations().get(0);
        assertThat(cart.getType()).isEqualTo("GET");
        assertThat(cart.getRps()).isEqualTo(100.0);
        assertThat(cart.getLatency()).isEqualTo(50.0);

        E2ESequenceSnapshot payOnly = scenarios.get(1);
        assertThat(payOnly.getProducts()).extracting(E2ESequenceSnapshot.ProductDraft::getUid)
                .containsExactly("PAY");
        assertThat(payOnly.getOperations()).extracting(E2ESequenceSnapshot.OperationDraft::getName)
                .containsExactly("/api/v1/pay");
        assertThat(payOnly.getOperationRelations()).hasSize(1);
        assertThat(payOnly.getOperationRelations().get(0).getCallerOperationExtUid()).isNull();
    }

    @Test
    @DisplayName("Вызов системы без cmdb исключается из снимка с замечанием")
    void excludesCallsToSystemsWithoutCmdb() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of());

        StructurizrDynamicViewDecomposer.Result result = decomposer.decompose(workspace(), "CHECKOUT", 42L);

        assertThat(result.snapshot().getScenarios().get(1).getOperations())
                .extracting(E2ESequenceSnapshot.OperationDraft::getName).doesNotContain("/legacy");
        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains(StructurizrDynamicViewDecomposer.EXCLUDE);
        assertThat(result.notices()).filteredOn(n -> "error".equals(n.level())).isEmpty();
    }

    @Test
    @DisplayName("Одно совпадение заполняет connectionOperationId, два совпадения оставляют null и не роняют прогон")
    void fillsConnectionOperationOnlyForUnambiguousMatch() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of(
                match(10, "CHECKOUT", "/api/v1/cart", "GET"),
                match(11, "CHECKOUT", "/api/v1/cart", "GET"),
                match(100, "PAY", "/api/v1/pay", "POST")));

        StructurizrDynamicViewDecomposer.Result result = decomposer.decompose(workspace(), "CHECKOUT", 42L);

        Map<String, Integer> connectionByName = result.snapshot().getScenarios().get(0).getOperations().stream()
                .collect(java.util.HashMap::new,
                        (map, op) -> map.put(op.getName(), op.getConnectionOperationId()), Map::putAll);
        assertThat(connectionByName).containsEntry("/api/v1/cart", null).containsEntry("/api/v1/pay", 100);
        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains(StructurizrDynamicViewDecomposer.AMBIGUOUS_MATCH);
        assertThat(result.notices()).filteredOn(n -> "error".equals(n.level())).isEmpty();
    }

    @Test
    @DisplayName("notFound и пустой ответ поиска оставляют connectionOperationId = null")
    void keepsNullForNotFound() throws Exception {
        MatchedArchOperation notFound = new MatchedArchOperation();
        notFound.setNotFound(true);
        notFound.setProductCode("PAY");
        notFound.setRequestedMethodName("/api/v1/pay");
        notFound.setType("POST");
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of(notFound));

        StructurizrDynamicViewDecomposer.Result result = decomposer.decompose(workspace(), "CHECKOUT", 42L);

        assertThat(result.snapshot().getScenarios()).flatExtracting(E2ESequenceSnapshot::getOperations)
                .extracting(E2ESequenceSnapshot.OperationDraft::getConnectionOperationId)
                .containsOnlyNulls();
    }

    @Test
    @DisplayName("Поиск вызывается один раз на весь набор различных кандидатов: name + type + alias продукта")
    void searchesOnceForDistinctCandidates() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of());

        decomposer.decompose(workspace(), "CHECKOUT", 42L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<OperationMatchCandidate>> captor = ArgumentCaptor.forClass(List.class);
        verify(productServiceClient, times(1)).searchMatchedOperations(captor.capture());
        assertThat(captor.getValue()).extracting(OperationMatchCandidate::getMethodName,
                        OperationMatchCandidate::getMethodType, OperationMatchCandidate::getProductCode)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("/api/v1/cart", "GET", "CHECKOUT"),
                        org.assertj.core.groups.Tuple.tuple("/api/v1/pay", "POST", "PAY"));
    }

    @Test
    @DisplayName("Недоступный поиск — ошибка transformer, снимок не пишется")
    void failsWhenSearchIsUnavailable() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList()))
                .thenThrow(new IllegalStateException("fdm-products недоступен"));

        StructurizrDynamicViewDecomposer.Result result = decomposer.decompose(workspace(), "CHECKOUT", 42L);

        assertThat(result.snapshot()).isNull();
        assertThat(result.pauseContext()).isNull();
        assertThat(result.notices()).filteredOn(n -> "error".equals(n.level()))
                .extracting(ArtifactNotice::code)
                .containsExactly(StructurizrDynamicViewDecomposer.SEARCH_UNAVAILABLE);
    }

    @Test
    @DisplayName("Контекст паузы: alias, docId и по каждой диаграмме key, name и методы с connectionOperationId")
    void buildsPauseContext() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of(
                match(100, "PAY", "/api/v1/pay", "POST")));

        StructurizrSequencePauseContext context = decomposer.decompose(workspace(), "CHECKOUT", 42L).pauseContext();

        assertThat(context.alias()).isEqualTo("CHECKOUT");
        assertThat(context.docId()).isEqualTo(42L);
        assertThat(context.diagrams()).extracting(StructurizrSequencePauseContext.Diagram::key)
                .containsExactly("checkout", "pay-only");
        assertThat(context.diagrams().get(0).methods())
                .extracting(StructurizrSequencePauseContext.Method::name,
                        StructurizrSequencePauseContext.Method::connectionOperationId)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("/api/v1/cart", null),
                        org.assertj.core.groups.Tuple.tuple("/api/v1/pay", 100));
        assertThat(objectMapper.writeValueAsString(context)).contains("\"connectionOperationId\":null");
    }

    private JsonNode workspace() throws Exception {
        return objectMapper.readTree(WORKSPACE);
    }

    private static MatchedArchOperation match(int id, String productCode, String name, String type) {
        MatchedArchOperation match = new MatchedArchOperation();
        match.setId(id);
        match.setName(name);
        match.setRequestedMethodName(name);
        match.setType(type);
        match.setProductCode(productCode);
        MatchedArchOperation.Ref iface = new MatchedArchOperation.Ref();
        iface.setId(id + 1000);
        iface.setCode("iface-" + id);
        match.setInterfaceObj(iface);
        return match;
    }
}
