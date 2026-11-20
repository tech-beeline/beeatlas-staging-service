package ru.beeline.staging.pipeline.transformer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import ru.beeline.staging.client.CapabilityServiceClient;
import ru.beeline.staging.client.ProductServiceClient;
import ru.beeline.staging.client.TechradarServiceClient;
import ru.beeline.staging.dto.notice.TransformResult;
import ru.beeline.staging.pipeline.StageContext;
import ru.beeline.staging.product.dto.ProductSummary;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

class StructurizrArchitectureTransformerTest {

    private static final String MNEMONIC = "MAPIC";
    private static final String SPEC_URL = "https://specs.example/orders.json";

    private MockRestServiceServer specServer;
    private ProductServiceClient productServiceClient;
    private CapabilityServiceClient capabilityServiceClient;
    private TechradarServiceClient techradarServiceClient;
    private StructurizrArchitectureTransformer transformer;

    @BeforeEach
    void setUp() {
        RestTemplate specRestTemplate = new RestTemplate();
        specServer = MockRestServiceServer.bindTo(specRestTemplate).build();
        ObjectMapper objectMapper = new ObjectMapper();
        productServiceClient = mock(ProductServiceClient.class);
        capabilityServiceClient = mock(CapabilityServiceClient.class);
        techradarServiceClient = mock(TechradarServiceClient.class);
        transformer = new StructurizrArchitectureTransformer(
                new ApiSpecMethodLoader(specRestTemplate, objectMapper),
                productServiceClient, capabilityServiceClient, techradarServiceClient, objectMapper);

        ProductSummary product = new ProductSummary();
        product.setId("66");
        product.setAlias(MNEMONIC);
        when(productServiceClient.getProductInfo(MNEMONIC)).thenReturn(Optional.of(product));
        when(capabilityServiceClient.fetchResponsibilityCodes("66")).thenReturn(List.of(MNEMONIC + ".checkout"));
        when(techradarServiceClient.fetchAllTech()).thenReturn(List.of(
                new TechradarServiceClient.TechEntry(18, "Java"),
                new TechradarServiceClient.TechEntry(7, "Kafka")));
    }

    private StructurizrArchitectureSnapshot transform(String workspace) throws Exception {
        TransformResult result = transformer.transform(MNEMONIC, workspace, StageContext.empty());
        return (StructurizrArchitectureSnapshot) result.snapshot();
    }

    @Test
    @DisplayName("landscape не попадает в контейнеры и не даёт технологию, но capability из него входит")
    void landscapeContainerExcludedButItsCapabilityIncluded() throws Exception {
        String workspace = workspaceOf("""
                {
                  "id": "10", "name": "Landscape", "technology": "Java",
                  "properties": { "source": "landscape", "external_name": "land" },
                  "components": [
                    { "id": "56", "name": "Оформление заказа", "description": "Оформление заказа",
                      "properties": { "type": "capability", "code": "checkout", "parents": "ORDERING" } }
                  ]
                }
                """);
        StructurizrArchitectureSnapshot snapshot = transform(workspace);

        assertThat(snapshot.getContainers()).isEmpty();
        assertThat(snapshot.getTechnologies()).isEmpty();
        assertThat(snapshot.getCapabilities()).singleElement().satisfies(capability -> {
            assertThat(capability.getCode()).isEqualTo("checkout");
            assertThat(capability.getStatus()).isEqualTo("Approved");
            assertThat(capability.getParents()).containsExactly("ORDERING");
            assertThat(capability.getExtUid()).isEqualTo("56");
        });
    }

    @Test
    @DisplayName("Контейнер без компонента type=api не попадает в containers[]")
    void containerWithoutApiExcluded() throws Exception {
        String workspace = workspaceOf("""
                {
                  "id": "11", "name": "NoApi", "properties": { "external_name": "noapi" },
                  "components": [ { "id": "1", "name": "db", "properties": { "type": "database" } } ]
                }
                """);
        assertThat(transform(workspace).getContainers()).isEmpty();
    }

    @Test
    @DisplayName("external_name собирает код контейнера и интерфейса; без external_name — код ext_")
    void codesFromExternalNameAndFallback() throws Exception {
        String workspace = workspaceOf("""
                {
                  "id": "12", "name": "App", "properties": { "external_name": "app" },
                  "components": [
                    { "id": "34", "name": "Orders API",
                      "properties": { "type": "api", "external_name": "orders-api", "protocol": "rest" } },
                    { "id": "35", "name": "Billing V2.Api",
                      "properties": { "type": "api", "protocol": "rest" } }
                  ]
                },
                {
                  "id": "13", "name": "My Service", "properties": {},
                  "components": [
                    { "id": "36", "name": "Inner", "properties": { "type": "api", "protocol": "rest" } }
                  ]
                }
                """);
        StructurizrArchitectureSnapshot snapshot = transform(workspace);

        assertThat(snapshot.getContainers()).hasSize(2);
        StructurizrArchitectureSnapshot.ContainerDraft app = snapshot.getContainers().get(0);
        assertThat(app.getCode()).isEqualTo("app.MAPIC");
        assertThat(app.getInterfaces()).extracting(StructurizrArchitectureSnapshot.InterfaceDraft::getCode)
                .containsExactly("orders-api.app.MAPIC", "ext_billing_v2_api.app.MAPIC");
        assertThat(snapshot.getContainers().get(1).getCode()).isEqualTo("ext_my_service.MAPIC");
        assertThat(snapshot.getContainers().get(1).getInterfaces().get(0).getCode())
                .isEqualTo("ext_inner.ext_my_service.MAPIC");
    }

    @Test
    @DisplayName("Метод REST из JSON-спецификации и SLA из properties компонента склеиваются")
    void restMethodMergedWithSla() throws Exception {
        specServer.expect(requestTo(SPEC_URL)).andRespond(withStatus(HttpStatus.OK)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"paths\":{\"/orders\":{\"get\":{\"summary\":\"list\"}}}}"));
        String workspace = workspaceOf("""
                {
                  "id": "12", "name": "App", "properties": { "external_name": "app" },
                  "components": [
                    { "id": "34", "name": "Orders API",
                      "properties": { "type": "api", "external_name": "orders-api", "protocol": "rest",
                                      "api_url": "%s",
                                      "GET /orders": "rps=100;latency=10;error_rate=0.5;tc=checkout" } }
                  ]
                }
                """.formatted(SPEC_URL));
        StructurizrArchitectureSnapshot snapshot = transform(workspace);

        List<StructurizrArchitectureSnapshot.MethodDraft> methods =
                snapshot.getContainers().get(0).getInterfaces().get(0).getMethods();
        assertThat(methods).singleElement().satisfies(method -> {
            assertThat(method.getName()).isEqualTo("GET /orders");
            assertThat(method.getRps()).isEqualTo(100.0);
            assertThat(method.getLatency()).isEqualTo(10.0);
            assertThat(method.getErrorRate()).isEqualTo(0.5);
            assertThat(method.getCapabilityCode()).isEqualTo("MAPIC.checkout");
        });
    }

    @Test
    @DisplayName("Неизвестный tc стирается, tc без префикса мнемоники дописывается")
    void capabilityCodeFixed() throws Exception {
        String workspace = workspaceOf("""
                {
                  "id": "12", "name": "App", "properties": { "external_name": "app" },
                  "components": [
                    { "id": "34", "name": "Orders API",
                      "properties": { "type": "api", "external_name": "orders-api", "tc": "checkout" } },
                    { "id": "35", "name": "Refund API",
                      "properties": { "type": "api", "external_name": "refund-api", "tc": "unknown-tc" } }
                  ]
                }
                """);
        StructurizrArchitectureSnapshot snapshot = transform(workspace);

        List<StructurizrArchitectureSnapshot.InterfaceDraft> interfaces =
                snapshot.getContainers().get(0).getInterfaces();
        assertThat(interfaces.get(0).getCapabilityCode()).isEqualTo("MAPIC.checkout");
        assertThat(interfaces.get(1).getCapabilityCode()).isNull();
    }

    @Test
    @DisplayName("fixCapabilityCode: код из ответственности остаётся как есть")
    void capabilityCodeKeptWhenKnown() {
        assertThat(StructurizrArchitectureTransformer.fixCapabilityCode(
                "MAPIC.checkout", MNEMONIC, Set.of("MAPIC.checkout"))).isEqualTo("MAPIC.checkout");
    }

    @Test
    @DisplayName("fixCapabilityCode: короткий tc=0009 находится без учёта регистра мнемоники")
    void shortMethodTcMatchedIgnoreCase() {
        Set<String> responsibility = Set.of("FDMSHOWCASEAPP.0009", "FDMSHOWCASEAPP.0012");
        assertThat(StructurizrArchitectureTransformer.fixCapabilityCode(
                "0009", "fdmshowcaseapp", responsibility)).isEqualTo("FDMSHOWCASEAPP.0009");
        assertThat(StructurizrArchitectureTransformer.fixCapabilityCode(
                "FDMSHOWCASEAPP.0012", "fdmshowcaseapp", responsibility)).isEqualTo("FDMSHOWCASEAPP.0012");
    }

    @Test
    @DisplayName("Один документ: ТС на методе (0009) и на интерфейсе (0012) — метод сохраняет свою")
    void methodTcSurvivesWhenInterfaceHasDifferentTc() throws Exception {
        when(capabilityServiceClient.fetchResponsibilityCodes("66")).thenReturn(List.of(
                "MAPIC.0009", "MAPIC.0012"));
        specServer.expect(requestTo(SPEC_URL)).andRespond(withStatus(HttpStatus.OK)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"paths\":{\"/diagram/elements\":{\"get\":{\"summary\":\"x\"}}}}"));

        String workspace = workspaceOf("""
                {
                  "id": "12", "name": "App", "properties": { "external_name": "app" },
                  "components": [
                    { "id": "34", "name": "Graph API",
                      "properties": {
                        "type": "api", "external_name": "graph-api", "protocol": "rest",
                        "api_url": "%s",
                        "tc": "MAPIC.0012",
                        "GET /diagram/elements": "rps=27;latency=100;error_rate=1.00;tc=0009"
                      } }
                  ]
                }
                """.formatted(SPEC_URL));
        StructurizrArchitectureSnapshot snapshot = transform(workspace);

        StructurizrArchitectureSnapshot.InterfaceDraft iface =
                snapshot.getContainers().get(0).getInterfaces().get(0);
        assertThat(iface.getCapabilityCode()).isEqualTo("MAPIC.0012");
        assertThat(iface.getMethods()).singleElement().satisfies(method -> {
            assertThat(method.getName()).isEqualTo("GET /diagram/elements");
            assertThat(method.getCapabilityCode()).isEqualTo("MAPIC.0009");
            assertThat(method.getRps()).isEqualTo(27.0);
        });
    }

    @Test
    @DisplayName("artifactUid в другом регистре не должен стирать method TC из responsibility")
    void lowercaseArtifactUidKeepsMethodTc() throws Exception {
        ProductSummary product = new ProductSummary();
        product.setId("66");
        product.setAlias("FDMSHOWCASEAPP");
        when(productServiceClient.getProductInfo("fdmshowcaseapp")).thenReturn(Optional.of(product));
        when(capabilityServiceClient.fetchResponsibilityCodes("66")).thenReturn(List.of(
                "FDMSHOWCASEAPP.0009", "FDMSHOWCASEAPP.0012"));
        specServer.expect(requestTo(SPEC_URL)).andRespond(withStatus(HttpStatus.OK)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"paths\":{\"/diagram/elements\":{\"get\":{}}}}"));

        String workspace = """
                {
                  "configuration": {},
                  "model": {
                    "properties": { "workspace_cmdb": "FDMSHOWCASEAPP" },
                    "softwareSystems": [ {
                      "id": "1", "name": "App",
                      "properties": { "cmdb": "FDMSHOWCASEAPP" },
                      "containers": [ {
                        "id": "10", "name": "C", "properties": { "external_name": "c" },
                        "components": [ {
                          "id": "34", "name": "API",
                          "properties": {
                            "type": "api", "external_name": "api", "protocol": "rest",
                            "api_url": "%s",
                            "tc": "FDMSHOWCASEAPP.0012",
                            "GET /diagram/elements": "rps=1;latency=1;error_rate=0;tc=0009"
                          }
                        } ]
                      } ]
                    } ]
                  },
                  "views": {}
                }
                """.formatted(SPEC_URL);

        TransformResult result = transformer.transform("fdmshowcaseapp", workspace, StageContext.empty());
        StructurizrArchitectureSnapshot snapshot = (StructurizrArchitectureSnapshot) result.snapshot();
        StructurizrArchitectureSnapshot.InterfaceDraft iface =
                snapshot.getContainers().get(0).getInterfaces().get(0);
        assertThat(iface.getCapabilityCode()).isEqualTo("FDMSHOWCASEAPP.0012");
        assertThat(iface.getMethods().get(0).getCapabilityCode()).isEqualTo("FDMSHOWCASEAPP.0009");
    }

    @Test
    @DisplayName("Компонент type=capability без parents не входит в снимок")
    void capabilityWithoutParentsExcluded() throws Exception {
        String workspace = workspaceOf("""
                {
                  "id": "10", "name": "C", "properties": {},
                  "components": [
                    { "id": "56", "name": "NoParents", "properties": { "type": "capability", "code": "orphan" } },
                    { "id": "57", "name": "NoCode", "properties": { "type": "capability", "parents": "A" } }
                  ]
                }
                """);
        assertThat(transform(workspace).getCapabilities()).isEmpty();
    }

    @Test
    @DisplayName("parents «A, B;C» дают три кода")
    void parentsSplitBySeparators() throws Exception {
        String workspace = workspaceOf("""
                {
                  "id": "10", "name": "C", "properties": {},
                  "components": [
                    { "id": "56", "name": "Cap",
                      "properties": { "type": "capability", "code": "checkout", "parents": "A, B;C" } }
                  ]
                }
                """);
        assertThat(transform(workspace).getCapabilities().get(0).getParents()).containsExactly("A", "B", "C");
    }

    @Test
    @DisplayName("«Java, Kafka» даёт две связи, «java 17» при метке java — ни одной")
    void technologyMatchingRequiresExactLabel() throws Exception {
        String twoTech = workspaceOf("""
                { "id": "10", "name": "A", "technology": "Java, Kafka", "properties": { "external_name": "a" },
                  "components": [ { "id": "1", "name": "api", "properties": { "type": "api" } } ] }
                """);
        assertThat(transform(twoTech).getTechnologies())
                .extracting(StructurizrArchitectureSnapshot.TechnologyDraft::getId)
                .containsExactly(18L, 7L);

        String versioned = workspaceOf("""
                { "id": "10", "name": "A", "technology": "java 17", "properties": { "external_name": "a" },
                  "components": [ { "id": "1", "name": "api", "properties": { "type": "api" } } ] }
                """);
        assertThat(transform(versioned).getTechnologies()).isEmpty();
    }

    @Test
    @DisplayName("Недоступный техрадар оставляет technologies пустым и не роняет трансформацию")
    void techradarUnavailableLeavesTechnologiesEmpty() throws Exception {
        when(techradarServiceClient.fetchAllTech()).thenThrow(new IllegalStateException("503"));
        String workspace = workspaceOf("""
                { "id": "10", "name": "A", "technology": "Java", "properties": { "external_name": "a" },
                  "components": [ { "id": "1", "name": "api", "properties": { "type": "api" } } ] }
                """);
        TransformResult result = transformer.transform(MNEMONIC, workspace, StageContext.empty());

        assertThat(((StructurizrArchitectureSnapshot) result.snapshot()).getTechnologies()).isEmpty();
        assertThat(result.notices())
                .anyMatch(notice -> StructurizrArchitectureTransformer.NOTICE_TECHRADAR_UNAVAILABLE.equals(notice.code())
                        && "warning".equals(notice.level()));
    }

    @Test
    @DisplayName("Недоступный capability не роняет трансформацию, короткие коды префиксуются мнемоникой")
    void capabilityUnavailableKeepsWorkspaceCodes() throws Exception {
        when(capabilityServiceClient.fetchResponsibilityCodes(any()))
                .thenThrow(new IllegalStateException("capability недоступен"));
        String workspace = workspaceOf("""
                { "id": "12", "name": "App", "properties": { "external_name": "app" },
                  "components": [
                    { "id": "34", "name": "Orders API",
                      "properties": { "type": "api", "external_name": "orders-api", "tc": "checkout" } } ] }
                """);
        TransformResult result = transformer.transform(MNEMONIC, workspace, StageContext.empty());

        StructurizrArchitectureSnapshot snapshot = (StructurizrArchitectureSnapshot) result.snapshot();
        assertThat(snapshot.getContainers().get(0).getInterfaces().get(0).getCapabilityCode())
                .isEqualTo("MAPIC.checkout");
        assertThat(result.notices())
                .anyMatch(notice -> StructurizrArchitectureTransformer.NOTICE_CAPABILITY_SKIPPED.equals(notice.code()));
    }

    @Test
    @DisplayName("SFDM-4267: технология стоит на контейнере, по полю technology которого она определилась")
    void technologiesArePlacedOnTheirContainer() throws Exception {
        String workspace = workspaceOf("""
                { "id": "10", "name": "App", "technology": "Kafka; Java, java", "properties": { "external_name": "app" },
                  "components": [ { "id": "1", "name": "api", "properties": { "type": "api" } } ] },
                { "id": "11", "name": "Worker", "technology": "java 17", "properties": { "external_name": "worker" },
                  "components": [ { "id": "2", "name": "jobs", "properties": { "type": "api" } } ] },
                { "id": "12", "name": "Billing", "technology": "Java", "properties": { "external_name": "billing" },
                  "components": [ { "id": "3", "name": "pay", "properties": { "type": "api" } } ] }
                """);
        StructurizrArchitectureSnapshot snapshot = transform(workspace);

        assertThat(snapshot.getContainers().get(0).getTechnologies())
                .extracting(StructurizrArchitectureSnapshot.TechnologyDraft::getLabel)
                .containsExactly("Kafka", "Java");
        assertThat(snapshot.getContainers().get(1).getTechnologies()).isEmpty();
        assertThat(snapshot.getContainers().get(2).getTechnologies())
                .extracting(StructurizrArchitectureSnapshot.TechnologyDraft::getId)
                .containsExactly(18L);
        assertThat(snapshot.getTechnologies())
                .extracting(StructurizrArchitectureSnapshot.TechnologyDraft::getId)
                .containsExactly(18L, 7L);
    }

    @Test
    @DisplayName("SFDM-4267: технология контейнера вне дерева остаётся только в плоском technologies[]")
    void technologyOfContainerOutsideTheTreeStaysFlat() throws Exception {
        String workspace = workspaceOf("""
                { "id": "10", "name": "App", "technology": "Java", "properties": { "external_name": "app" },
                  "components": [ { "id": "1", "name": "api", "properties": { "type": "api" } } ] },
                { "id": "11", "name": "Queue", "technology": "Kafka", "properties": { "external_name": "queue" },
                  "components": [] },
                { "id": "13", "name": "Landscape", "technology": "Kafka",
                  "properties": { "source": "landscape", "external_name": "land" },
                  "components": [ { "id": "4", "name": "api", "properties": { "type": "api" } } ] }
                """);
        StructurizrArchitectureSnapshot snapshot = transform(workspace);

        assertThat(snapshot.getContainers()).singleElement().satisfies(container ->
                assertThat(container.getTechnologies())
                        .extracting(StructurizrArchitectureSnapshot.TechnologyDraft::getLabel)
                        .containsExactly("Java"));
        assertThat(snapshot.getTechnologies())
                .extracting(StructurizrArchitectureSnapshot.TechnologyDraft::getLabel)
                .containsExactly("Java", "Kafka");
    }

    @Test
    @DisplayName("SFDM-4267: недоступный техрадар оставляет technologies контейнера пустым")
    void techradarUnavailableLeavesContainerTechnologiesEmpty() throws Exception {
        when(techradarServiceClient.fetchAllTech()).thenThrow(new IllegalStateException("503"));
        String workspace = workspaceOf("""
                { "id": "10", "name": "A", "technology": "Java", "properties": { "external_name": "a" },
                  "components": [ { "id": "1", "name": "api", "properties": { "type": "api" } } ] }
                """);

        assertThat(transform(workspace).getContainers().get(0).getTechnologies()).isEmpty();
    }

    private static String workspaceOf(String containersJson) {
        return """
                {
                  "model": {
                    "properties": { "workspace_cmdb": "MAPIC", "architect": "architect" },
                    "softwareSystems": [
                      { "id": "1", "name": "Mapic", "properties": { "cmdb": "mapic" },
                        "containers": [ %s ] }
                    ]
                  }
                }
                """.formatted(containersJson);
    }
}
