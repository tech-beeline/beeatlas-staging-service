package ru.beeline.staging.pipeline.manual;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.RawDataRef;
import ru.beeline.staging.dto.pipelinerun.PipelineRunDecisionsRequest;
import ru.beeline.staging.dto.pipelinerun.UseCaseMappingRequest;
import ru.beeline.staging.exception.PipelineRunBadRequestException;
import ru.beeline.staging.pipeline.PipelineDefinitions;
import ru.beeline.staging.pipeline.transformer.StructurizrArchitectureSnapshot;
import ru.beeline.staging.repository.ImportDecisionRepository;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.RawDataRefRepository;
import ru.beeline.staging.service.PipelineExecutionService;
import ru.beeline.staging.service.PipelineHitlService;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StructurizrArchitectureManualOperationsTest {

    private static final long RUN_ID = 4267L;
    private static final long RAW_DATA_REF_ID = 9001L;
    private static final String TYPE = "structurizr-architecture";

    private final ObjectMapper objectMapper = new ObjectMapper();

    private PipelineRunRepository pipelineRunRepository;
    private RawDataRefRepository rawDataRefRepository;
    private PipelineExecutionService pipelineExecutionService;
    private ImportDecisionRepository importDecisionRepository;
    private UseCaseMappingService useCaseMappingService;
    private ManualOperations manualOperations;
    private PipelineHitlService hitlService;
    private PipelineRun run;
    private RawDataRef ref;

    @BeforeEach
    void setUp() {
        pipelineRunRepository = mock(PipelineRunRepository.class);
        rawDataRefRepository = mock(RawDataRefRepository.class);
        pipelineExecutionService = mock(PipelineExecutionService.class);
        importDecisionRepository = mock(ImportDecisionRepository.class);
        useCaseMappingService = mock(UseCaseMappingService.class);
        manualOperations = new ManualOperations(List.of(
                new StructurizrArchitectureManualOperations(pipelineRunRepository, rawDataRefRepository, objectMapper),
                new E2ePlantUmlManualOperations(pipelineRunRepository, objectMapper),
                new StructurizrSequenceManualOperations(pipelineRunRepository, objectMapper)));
        manualOperations.init();
        hitlService = new PipelineHitlService(pipelineRunRepository, importDecisionRepository, pipelineExecutionService,
                new SimpleMeterRegistry(), manualOperations, useCaseMappingService);

        run = new PipelineRun();
        run.setId(RUN_ID);
        run.setArtifactUid("MAPIC");
        run.setArtifactType(TYPE);
        run.setStatus("awaiting_review");
        run.setBranch("design");
        run.setPayload("{\"docId\":1042}");
        run.setRawDataRefId(RAW_DATA_REF_ID);
        when(pipelineRunRepository.findById(RUN_ID)).thenReturn(Optional.of(run));

        ref = new RawDataRef();
        ref.setId(RAW_DATA_REF_ID);
        when(rawDataRefRepository.findById(RAW_DATA_REF_ID)).thenReturn(Optional.of(ref));
    }

    @Test
    @DisplayName("В цепочке structurizr-architecture стадия manual стоит между saver и publisher")
    void manualStageSitsBetweenSaverAndPublisher() {
        PipelineDefinitions definitions = new PipelineDefinitions();

        assertThat(definitions.moduleMapFor(TYPE))
                .containsEntry("manual", ManualOperations.MODULE_CODE)
                .doesNotContainKey("pre-adapter");
        List<String> order = PipelineDefinitions.STAGE_ORDER.stream()
                .filter(stage -> definitions.hasStage(TYPE, stage))
                .toList();
        assertThat(order).containsExactly("adapter", "validator", "transformer", "saver", "manual", "publisher");
    }

    @Test
    @DisplayName("Пример из задачи: дерево MAPIC с Java на контейнере и checkout на интерфейсе и методе")
    void buildsTheTreeFromTheExample() throws Exception {
        ref.setCanonicalSnapshotJson("""
                {
                  "product": { "uid": "MAPIC", "name": "Mapic" },
                  "containers": [
                    { "code": "app.MAPIC", "name": "App", "extUid": "12",
                      "technologies": [ { "id": 18, "label": "Java" } ],
                      "interfaces": [
                        { "code": "orders-api.app.MAPIC", "name": "Orders API", "protocol": "rest",
                          "specification": "https://specs.example/orders.yaml",
                          "capabilityCode": "MAPIC.checkout", "extUid": "34",
                          "methods": [
                            { "name": "GET /orders", "rps": 100, "latency": 10, "errorRate": 0.5,
                              "capabilityCode": "MAPIC.checkout" }
                          ] }
                      ] }
                  ],
                  "capabilities": [
                    { "code": "checkout", "name": "Оформление заказа", "description": "Оформление заказа",
                      "author": "architect", "owner": "architect", "status": "Approved", "parents": ["ORDERING"],
                      "version": "1.0", "goalFrom": null, "goalTo": null, "extUid": "56" }
                  ],
                  "technologies": [ { "id": 18, "label": "Java" } ]
                }
                """);
        String capability = """
                { "code": "MAPIC.checkout", "name": "Оформление заказа", "description": "Оформление заказа",
                  "author": "architect", "owner": "architect", "status": "Approved", "parents": ["ORDERING"],
                  "version": "1.0", "goalFrom": null, "goalTo": null, "extUid": "56" }
                """;
        JsonNode expected = objectMapper.readTree("""
                {
                  "alias": "MAPIC", "branch": "design", "docId": 1042,
                  "product": { "name": "Mapic", "description": null, "version": null, "author": null },
                  "containers": [
                    { "code": "app.MAPIC", "name": "App", "description": null, "version": null,
                      "technologies": [ { "id": 18, "label": "Java" } ],
                      "interfaces": [
                        { "code": "orders-api.app.MAPIC", "name": "Orders API", "description": null, "version": null,
                          "protocol": "rest", "specification": "https://specs.example/orders.yaml",
                          "capability": %s,
                          "methods": [
                            { "name": "GET /orders", "description": null, "capability": %s,
                              "sla": { "rps": 100, "latency": 10, "errorRate": 0.5 } }
                          ] }
                      ] }
                  ]
                }
                """.formatted(capability, capability));

        JsonNode actual = objectMapper.readTree(objectMapper.writeValueAsString(manualOperations.pauseContext(TYPE, RUN_ID)));
        assertThat(actual).isEqualTo(expected);
    }

    @Test
    @DisplayName("rps, latency и errorRate переносятся в sla метода; нет числа — null; у интерфейса sla нет")
    void slaIsCarriedToTheMethod() throws Exception {
        StructurizrArchitectureSnapshot snapshot = snapshot();
        StructurizrArchitectureSnapshot.MethodDraft full = method("GET /orders", "MAPIC.checkout");
        full.setRps(100.0);
        full.setLatency(10.0);
        full.setErrorRate(0.5);
        StructurizrArchitectureSnapshot.MethodDraft partial = method("POST /orders", null);
        partial.setLatency(25.0);
        snapshot.getContainers().add(container("app.MAPIC",
                iface("orders-api.app.MAPIC", "MAPIC.checkout", full, partial)));
        store(snapshot);

        JsonNode iface = context().path("containers").get(0).path("interfaces").get(0);
        assertThat(iface.has("sla")).isFalse();
        JsonNode fullSla = iface.path("methods").get(0).path("sla");
        assertThat(fullSla.path("rps").asDouble()).isEqualTo(100.0);
        assertThat(fullSla.path("latency").asDouble()).isEqualTo(10.0);
        assertThat(fullSla.path("errorRate").asDouble()).isEqualTo(0.5);
        JsonNode partialSla = iface.path("methods").get(1).path("sla");
        assertThat(partialSla.isObject()).isTrue();
        assertThat(partialSla.get("rps").isNull()).isTrue();
        assertThat(partialSla.path("latency").asDouble()).isEqualTo(25.0);
        assertThat(partialSla.get("errorRate").isNull()).isTrue();
        assertThat(iface.path("methods").get(0).has("parameters")).isFalse();
        assertThat(iface.path("methods").get(0).has("returnType")).isFalse();
    }

    @Test
    @DisplayName("Java контейнера app не появляется на другом контейнере; пустой technologies — []")
    void technologyStaysOnItsContainer() throws Exception {
        StructurizrArchitectureSnapshot snapshot = snapshot();
        StructurizrArchitectureSnapshot.ContainerDraft app = container("app.MAPIC",
                iface("orders-api.app.MAPIC", null));
        app.getTechnologies().add(technology(18L, "Java"));
        StructurizrArchitectureSnapshot.ContainerDraft worker = container("worker.MAPIC",
                iface("jobs-api.worker.MAPIC", null));
        snapshot.getContainers().add(app);
        snapshot.getContainers().add(worker);
        snapshot.getTechnologies().add(technology(18L, "Java"));
        store(snapshot);

        JsonNode containers = context().path("containers");
        assertThat(containers.get(0).path("technologies")).hasSize(1);
        assertThat(containers.get(0).path("technologies").get(0).path("label").asText()).isEqualTo("Java");
        assertThat(containers.get(1).path("technologies").isArray()).isTrue();
        assertThat(containers.get(1).path("technologies")).isEmpty();
    }

    @Test
    @DisplayName("checkout стоит на интерфейсе и на методе с этим capabilityCode, на методе без кода — null")
    void capabilityIsPlacedOnlyWhereReferenced() throws Exception {
        StructurizrArchitectureSnapshot snapshot = snapshot();
        snapshot.getContainers().add(container("app.MAPIC", iface("orders-api.app.MAPIC", "MAPIC.checkout",
                method("GET /orders", "MAPIC.checkout"), method("GET /health", null))));
        snapshot.getCapabilities().add(capability("checkout", "Оформление заказа"));
        store(snapshot);

        JsonNode iface = context().path("containers").get(0).path("interfaces").get(0);
        assertThat(iface.path("capability").path("code").asText()).isEqualTo("MAPIC.checkout");
        assertThat(iface.path("capability").path("name").asText()).isEqualTo("Оформление заказа");
        assertThat(iface.path("methods").get(0).path("capability").path("code").asText()).isEqualTo("MAPIC.checkout");
        assertThat(iface.path("methods").get(0).path("capability").path("parents").get(0).asText())
                .isEqualTo("ORDERING");
        assertThat(iface.path("methods").get(1).get("capability").isNull()).isTrue();
    }

    @Test
    @DisplayName("Код без префикса совпадает с карточкой напрямую; карточки нет — заполнен только code")
    void capabilityCardIsMatchedWithOrWithoutPrefix() throws Exception {
        StructurizrArchitectureSnapshot snapshot = snapshot();
        snapshot.getContainers().add(container("app.MAPIC", iface("orders-api.app.MAPIC", "checkout",
                method("GET /orders", "MAPIC.unknown"))));
        snapshot.getCapabilities().add(capability("checkout", "Первая"));
        snapshot.getCapabilities().add(capability("checkout", "Вторая"));
        store(snapshot);

        JsonNode iface = context().path("containers").get(0).path("interfaces").get(0);
        assertThat(iface.path("capability").path("code").asText()).isEqualTo("checkout");
        assertThat(iface.path("capability").path("name").asText()).isEqualTo("Первая");
        JsonNode unknown = iface.path("methods").get(0).path("capability");
        assertThat(unknown.path("code").asText()).isEqualTo("MAPIC.unknown");
        assertThat(unknown.get("name").isNull()).isTrue();
        assertThat(unknown.get("status").isNull()).isTrue();
        assertThat(unknown.path("parents").isArray()).isTrue();
        assertThat(unknown.path("parents")).isEmpty();
    }

    @Test
    @DisplayName("Capability без ссылки и технология вне дерева в result не входят; корневых списков нет")
    void unreferencedCapabilityAndTechnologyAreNotShown() throws Exception {
        StructurizrArchitectureSnapshot snapshot = snapshot();
        snapshot.getContainers().add(container("app.MAPIC", iface("orders-api.app.MAPIC", null,
                method("GET /orders", null))));
        snapshot.getCapabilities().add(capability("orphan", "Ни на что не ссылается"));
        snapshot.getTechnologies().add(technology(7L, "Kafka"));
        store(snapshot);

        JsonNode context = context();
        assertThat(context.has("capabilities")).isFalse();
        assertThat(context.has("technologies")).isFalse();
        assertThat(context.toString()).doesNotContain("orphan").doesNotContain("Kafka");
        JsonNode container = context.path("containers").get(0);
        assertThat(container.has("extUid")).isFalse();
        assertThat(container.path("interfaces").get(0).has("extUid")).isFalse();
    }

    @Test
    @DisplayName("Пустой containers снимка даёт containers = [] и всё равно ставит паузу")
    void emptySnapshotStillPauses() throws Exception {
        store(snapshot());

        assertThat(manualOperations.reviewable(TYPE, RUN_ID)).isTrue();
        assertThat(manualOperations.unmappedParts(TYPE, RUN_ID)).isEmpty();
        JsonNode containers = context().path("containers");
        assertThat(containers.isArray()).isTrue();
        assertThat(containers).isEmpty();
    }

    @Test
    @DisplayName("Нет docId в payload — docId = null; ветка из pipeline_runs.branch")
    void docIdIsNullWhenAbsent() throws Exception {
        run.setPayload("{\"branch\":\"other\"}");
        store(snapshot());

        JsonNode context = context();
        assertThat(context.has("docId")).isTrue();
        assertThat(context.get("docId").isNull()).isTrue();
        assertThat(context.path("branch").asText()).isEqualTo("design");
        assertThat(context.path("alias").asText()).isEqualTo("MAPIC");
    }

    @Test
    @DisplayName("Снимка нет или он не JSON — result = null, пауза не снимается")
    void missingOrBrokenSnapshotGivesNull() {
        ref.setCanonicalSnapshotJson(null);
        assertThat(manualOperations.pauseContext(TYPE, RUN_ID)).isNull();
        assertThat(manualOperations.reviewable(TYPE, RUN_ID)).isTrue();

        ref.setCanonicalSnapshotJson("not a json {");
        assertThat(manualOperations.pauseContext(TYPE, RUN_ID)).isNull();

        when(rawDataRefRepository.findById(RAW_DATA_REF_ID)).thenReturn(Optional.empty());
        assertThat(manualOperations.pauseContext(TYPE, RUN_ID)).isNull();
    }

    @Test
    @DisplayName("Контекст читается из canonical_snapshot_json, draft_json не используется")
    void draftJsonIsIgnored() throws Exception {
        run.setDraftJson("{\"alias\":\"FROM-DRAFT\"}");
        store(snapshot());

        assertThat(context().path("alias").asText()).isEqualTo("MAPIC");
        assertThat(context().has("containers")).isTrue();
    }

    @Test
    @DisplayName("apply продолжает цепочку к publisher, снимок не меняется")
    void applyContinuesToPublisher() throws Exception {
        store(snapshot());
        String before = ref.getCanonicalSnapshotJson();
        when(pipelineRunRepository.markApplying(RUN_ID)).thenReturn(1);

        assertThat(hitlService.apply(RUN_ID, null).status()).isEqualTo("applying");
        verify(pipelineExecutionService).submitArtifactChain(RUN_ID, TYPE, TYPE);
        assertThat(ref.getCanonicalSnapshotJson()).isEqualTo(before);
        verify(rawDataRefRepository, never()).save(any());
    }

    @Test
    @DisplayName("decline даёт completed_without_publish и не продолжает цепочку к publisher")
    void declineDoesNotPublish() {
        when(pipelineRunRepository.markDeclined(RUN_ID)).thenReturn(1);

        assertThat(hitlService.decline(RUN_ID).status()).isEqualTo("completed_without_publish");
        verify(pipelineExecutionService, never()).submitArtifactChain(anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("POST .../decisions — 400, снимок тот же")
    void rejectsDecisions() throws Exception {
        store(snapshot());
        String before = ref.getCanonicalSnapshotJson();
        PipelineRunDecisionsRequest request = new PipelineRunDecisionsRequest();
        request.setDecisions(List.of(new PipelineRunDecisionsRequest.Decision()));

        assertThatThrownBy(() -> hitlService.decide(RUN_ID, request))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessage("Для типа structurizr-architecture решения не принимаются: доступны только apply и decline");
        verifyNoInteractions(importDecisionRepository);
        verify(pipelineRunRepository, never()).markReviewing(anyLong());
        assertThat(ref.getCanonicalSnapshotJson()).isEqualTo(before);
    }

    @Test
    @DisplayName("POST .../usecase-mappings — 400 для любого типа решения, снимок тот же")
    void rejectsUseCaseMappings() throws Exception {
        store(snapshot());
        String before = ref.getCanonicalSnapshotJson();

        for (String type : List.of("map_existing", "planned", "product", "exists_unspecified", "develop",
                "not_a_call")) {
            UseCaseMappingRequest request = new UseCaseMappingRequest();
            request.setType(type);
            assertThatThrownBy(() -> hitlService.mapUseCase(RUN_ID, request))
                    .isInstanceOf(PipelineRunBadRequestException.class)
                    .hasMessage("Сопоставления поддерживаются только для usecase: artifactType=structurizr-architecture");
        }
        verifyNoInteractions(useCaseMappingService);
        verify(pipelineRunRepository, never()).markReviewing(anyLong());
        assertThat(ref.getCanonicalSnapshotJson()).isEqualTo(before);
    }

    @Test
    @DisplayName("e2e-plantuml и structurizr-sequence по-прежнему читают контекст из draft_json")
    void otherTypesStillReadDraftJson() {
        run.setDraftJson("{\"alias\":\"FROM-DRAFT\"}");

        assertThat(manualOperations.pauseContext("e2e-plantuml", RUN_ID).path("alias").asText())
                .isEqualTo("FROM-DRAFT");
        assertThat(manualOperations.pauseContext("structurizr-sequence", RUN_ID).path("alias").asText())
                .isEqualTo("FROM-DRAFT");
    }

    // ---------------------------------------------------------------- снимок

    private JsonNode context() {
        return manualOperations.pauseContext(TYPE, RUN_ID);
    }

    private void store(StructurizrArchitectureSnapshot snapshot) throws Exception {
        ref.setCanonicalSnapshotJson(objectMapper.writeValueAsString(snapshot));
    }

    private static StructurizrArchitectureSnapshot snapshot() {
        StructurizrArchitectureSnapshot snapshot = new StructurizrArchitectureSnapshot();
        StructurizrArchitectureSnapshot.ProductDraft product = new StructurizrArchitectureSnapshot.ProductDraft();
        product.setUid("MAPIC");
        product.setName("Mapic");
        snapshot.setProduct(product);
        return snapshot;
    }

    private static StructurizrArchitectureSnapshot.ContainerDraft container(String code,
            StructurizrArchitectureSnapshot.InterfaceDraft... interfaces) {
        StructurizrArchitectureSnapshot.ContainerDraft container = new StructurizrArchitectureSnapshot.ContainerDraft();
        container.setCode(code);
        container.setName(code);
        container.setExtUid("ext-" + code);
        container.setInterfaces(new ArrayList<>(List.of(interfaces)));
        return container;
    }

    private static StructurizrArchitectureSnapshot.InterfaceDraft iface(String code, String capabilityCode,
            StructurizrArchitectureSnapshot.MethodDraft... methods) {
        StructurizrArchitectureSnapshot.InterfaceDraft iface = new StructurizrArchitectureSnapshot.InterfaceDraft();
        iface.setCode(code);
        iface.setName(code);
        iface.setProtocol("rest");
        iface.setCapabilityCode(capabilityCode);
        iface.setExtUid("ext-" + code);
        iface.setMethods(new ArrayList<>(List.of(methods)));
        return iface;
    }

    private static StructurizrArchitectureSnapshot.MethodDraft method(String name, String capabilityCode) {
        StructurizrArchitectureSnapshot.MethodDraft method = new StructurizrArchitectureSnapshot.MethodDraft();
        method.setName(name);
        method.setCapabilityCode(capabilityCode);
        return method;
    }

    private static StructurizrArchitectureSnapshot.CapabilityDraft capability(String code, String name) {
        StructurizrArchitectureSnapshot.CapabilityDraft capability = new StructurizrArchitectureSnapshot.CapabilityDraft();
        capability.setCode(code);
        capability.setName(name);
        capability.setStatus("Approved");
        capability.setParents(List.of("ORDERING"));
        return capability;
    }

    private static StructurizrArchitectureSnapshot.TechnologyDraft technology(Long id, String label) {
        StructurizrArchitectureSnapshot.TechnologyDraft technology = new StructurizrArchitectureSnapshot.TechnologyDraft();
        technology.setId(id);
        technology.setLabel(label);
        return technology;
    }
}
