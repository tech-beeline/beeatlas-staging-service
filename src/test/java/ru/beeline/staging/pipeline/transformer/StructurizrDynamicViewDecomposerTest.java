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
import static org.assertj.core.api.Assertions.tuple;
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

    /** Два вызова GET /a у разных родителей и UNKNOWN-вызов продукта PAY во второй диаграмме. */
    private static final String REPEAT_WORKSPACE = """
            {
              "model": {
                "properties": {"workspace_cmdb": "CHECKOUT"},
                "people": [
                  {"id": "1", "name": "Покупатель", "relationships": [
                    {"id": "ra", "sourceId": "1", "destinationId": "3", "description": "GET /a"},
                    {"id": "ru", "sourceId": "1", "destinationId": "6", "description": "Получает выписку"}
                  ]}
                ],
                "softwareSystems": [
                  {"id": "2", "name": "Checkout", "properties": {"cmdb": "CHECKOUT"},
                   "containers": [
                     {"id": "3", "name": "Checkout API", "properties": {"external_name": "checkout-api"},
                      "relationships": [
                        {"id": "rb", "sourceId": "3", "destinationId": "6", "description": "POST /b"},
                        {"id": "rc", "sourceId": "3", "destinationId": "6", "description": "POST /c"}
                      ]}
                   ]},
                  {"id": "5", "name": "Payments", "properties": {"cmdb": "PAY"},
                   "containers": [
                     {"id": "6", "name": "Pay API", "properties": {"external_name": "pay-api"}}
                   ]}
                ]
              },
              "views": {
                "dynamicViews": [
                  {"key": "repeat", "elementId": "2",
                   "relationships": [{"id": "ra", "order": "1"}, {"id": "rb", "order": "2"},
                                     {"id": "ra", "order": "3"}, {"id": "rc", "order": "4"}]},
                  {"key": "unknown", "elementId": "2",
                   "relationships": [{"id": "ru", "order": "1"}]}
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
    @DisplayName("SFDM-4268: две dynamic view — две sequence с uid, name, description и деревом вызовов")
    void buildsOneSequencePerDynamicView() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of());

        StructurizrSequencePauseContext context = decomposer.decompose(workspace(), "CHECKOUT", "design", 42L)
                .pauseContext();

        assertThat(context.alias()).isEqualTo("CHECKOUT");
        assertThat(context.branch()).isEqualTo("design");
        assertThat(context.docId()).isEqualTo(42L);
        assertThat(context.sequences()).extracting(StructurizrSequencePauseContext.Sequence::uid,
                        StructurizrSequencePauseContext.Sequence::name,
                        StructurizrSequencePauseContext.Sequence::description)
                .containsExactly(tuple("checkout", "Оформление заказа", "Оформление заказа"),
                        tuple("pay-only", "pay-only", null));
    }

    @Test
    @DisplayName("SFDM-4268: ребёнок стоит под вызовом, который был активной операцией вызывающего")
    void childIsAttachedToTheActiveCallOfTheCaller() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of());

        StructurizrSequencePauseContext context = decomposer.decompose(workspace(), "CHECKOUT", 42L).pauseContext();

        List<StructurizrSequencePauseContext.Call> roots = context.sequences().get(0).calls();
        assertThat(roots).singleElement().satisfies(root -> {
            assertThat(root.order()).isZero();
            assertThat(root.type()).isEqualTo("GET");
            assertThat(root.name()).isEqualTo("/api/v1/cart");
            assertThat(root.productAlias()).isEqualTo("CHECKOUT");
            assertThat(root.calls()).singleElement().satisfies(child -> {
                assertThat(child.order()).isZero();
                assertThat(child.type()).isEqualTo("POST");
                assertThat(child.name()).isEqualTo("/api/v1/pay");
                assertThat(child.productAlias()).isEqualTo("PAY");
                assertThat(child.calls()).isEmpty();
            });
        });
        // вызов системы без cmdb в operation_relations не попал — в дереве его тоже нет
        assertThat(context.sequences().get(1).calls()).extracting(StructurizrSequencePauseContext.Call::name)
                .containsExactly("/api/v1/pay");
    }

    @Test
    @DisplayName("SFDM-4268: второй вызов того же метода — второй узел, детей первого он не забирает")
    void repeatedCallIsASeparateNode() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of(
                match(20, "CHECKOUT", "/a", "GET")));

        StructurizrDynamicViewDecomposer.Result result = decomposer.decompose(
                objectMapper.readTree(REPEAT_WORKSPACE), "CHECKOUT", 42L);

        List<StructurizrSequencePauseContext.Call> roots = result.pauseContext().sequences().get(0).calls();
        assertThat(roots).extracting(StructurizrSequencePauseContext.Call::name).containsExactly("/a", "/a");
        assertThat(roots.get(0).calls()).extracting(StructurizrSequencePauseContext.Call::name)
                .containsExactly("/b");
        assertThat(roots.get(1).calls()).extracting(StructurizrSequencePauseContext.Call::name)
                .containsExactly("/c");
        assertThat(roots).extracting(call -> call.match().connectionOperationId()).containsExactly(20, 20);
        // order в дереве — с нуля среди детей узла, callOrder связи в каноне продолжает нумерацию по операции
        assertThat(roots).extracting(StructurizrSequencePauseContext.Call::order).containsExactly(0, 1);
        assertThat(roots.get(0).calls().get(0).order()).isZero();
        assertThat(roots.get(1).calls().get(0).order()).isZero();
        assertThat(result.snapshot().getScenarios().get(0).getOperationRelations())
                .extracting(E2ESequenceSnapshot.OperationRelationDraft::getCallOrder)
                .containsExactly(0, 0, 1, 1);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<OperationMatchCandidate>> captor = ArgumentCaptor.forClass(List.class);
        verify(productServiceClient, times(1)).searchMatchedOperations(captor.capture());
        assertThat(captor.getValue()).extracting(OperationMatchCandidate::getMethodName)
                .containsExactly("/a", "/b", "/c");
    }

    @Test
    @DisplayName("SFDM-4268: одна строка поиска заполняет match, две строки дают not_found")
    void matchIsFilledOnlyForSingleRow() throws Exception {
        MatchedArchOperation pay = match(100, "PAY", "/api/v1/pay", "POST");
        pay.getInterfaceObj().setName("Pay REST");
        MatchedArchOperation.Ref container = new MatchedArchOperation.Ref();
        container.setCode("pay-api");
        container.setName("Pay API");
        pay.setContainer(container);
        MatchedArchOperation.ProductRef product = new MatchedArchOperation.ProductRef();
        product.setAlias("PAY");
        product.setName("Payments");
        pay.setProduct(product);
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of(
                match(10, "CHECKOUT", "/api/v1/cart", "GET"),
                match(11, "CHECKOUT", "/api/v1/cart", "GET"),
                pay));

        StructurizrDynamicViewDecomposer.Result result = decomposer.decompose(workspace(), "CHECKOUT", 42L);

        StructurizrSequencePauseContext.Call cart = result.pauseContext().sequences().get(0).calls().get(0);
        assertThat(cart.match()).isEqualTo(StructurizrSequencePauseContext.Match.of("not_found"));
        assertThat(cart.calls().get(0).match()).isEqualTo(new StructurizrSequencePauseContext.Match("matched", 100,
                "/api/v1/pay", "POST", "iface-100", "Pay REST", "pay-api", "Pay API", "PAY", "Payments"));
        // тот же результат поиска копируется на узел второй sequence
        assertThat(result.pauseContext().sequences().get(1).calls().get(0).match().connectionOperationId())
                .isEqualTo(100);
        // в снимке и в узле один и тот же connectionOperationId
        assertThat(result.snapshot().getScenarios().get(0).getOperations())
                .extracting(E2ESequenceSnapshot.OperationDraft::getName,
                        E2ESequenceSnapshot.OperationDraft::getConnectionOperationId)
                .containsExactlyInAnyOrder(tuple("/api/v1/cart", null), tuple("/api/v1/pay", 100));
    }

    @Test
    @DisplayName("SFDM-4268: UNKNOWN даёт skipped и не входит в кандидаты поиска")
    void unknownCallIsSkippedAndNotSearched() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of());

        StructurizrDynamicViewDecomposer.Result result = decomposer.decompose(
                objectMapper.readTree(REPEAT_WORKSPACE), "CHECKOUT", 42L);

        StructurizrSequencePauseContext.Call unknown = result.pauseContext().sequences().get(1).calls().get(0);
        assertThat(unknown.type()).isEqualTo("UNKNOWN");
        assertThat(unknown.productAlias()).isEqualTo("PAY");
        assertThat(unknown.match()).isEqualTo(StructurizrSequencePauseContext.Match.of("skipped"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<OperationMatchCandidate>> captor = ArgumentCaptor.forClass(List.class);
        verify(productServiceClient).searchMatchedOperations(captor.capture());
        assertThat(captor.getValue()).extracting(OperationMatchCandidate::getMethodType).doesNotContain("UNKNOWN");
    }

    @Test
    @DisplayName("SFDM-4268: в JSON контекста match и пустые поля выводятся с null, плоского methods нет")
    void serializesNullsExplicitly() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of());
        StructurizrSequencePauseContext context = decomposer.decompose(workspace(), "CHECKOUT", 42L).pauseContext();

        ObjectMapper nonNull = new ObjectMapper()
                .setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
        JsonNode json = nonNull.readTree(nonNull.writeValueAsString(context));

        assertThat(json.has("branch")).isTrue();
        assertThat(json.has("diagrams")).isFalse();
        JsonNode payOnly = json.path("sequences").get(1);
        assertThat(payOnly.has("description")).isTrue();
        assertThat(payOnly.get("description").isNull()).isTrue();
        JsonNode match = payOnly.path("calls").get(0).path("match");
        assertThat(match.path("status").asText()).isEqualTo("not_found");
        for (String field : List.of("connectionOperationId", "operationName", "operationType", "interfaceCode",
                "interfaceName", "containerCode", "containerName", "productAlias", "productName")) {
            assertThat(match.has(field)).as(field).isTrue();
            assertThat(match.get(field).isNull()).as(field).isTrue();
        }
        assertThat(payOnly.path("calls").get(0).path("calls").isArray()).isTrue();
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
