package ru.beeline.staging.pipeline.exec;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.beeline.staging.client.ProductServiceClient;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.RawDataRef;
import ru.beeline.staging.pipeline.transformer.StructurizrDynamicViewDecomposer;
import ru.beeline.staging.pipeline.transformer.StructurizrSequenceTransformer;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.RawDataRefRepository;
import ru.beeline.staging.repository.SourceSystemRepository;
import ru.beeline.staging.service.ModuleResolver;
import ru.beeline.staging.service.PipelineRunService;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SFDM-4268: transformer structurizr-sequence пишет дерево паузы в draft_json; недоступный поиск роняет
 * стадию до паузы и draft_json не пишет.
 */
class StructurizrSequenceTransformerStageTest {

    private static final long RUN_ID = 4268L;
    private static final long RAW_DATA_REF_ID = 55L;
    private static final String TYPE = "structurizr-sequence";

    private static final String WORKSPACE = """
            {
              "model": {
                "properties": {"workspace_cmdb": "MAPIC"},
                "people": [
                  {"id": "1", "name": "Покупатель", "relationships": [
                    {"id": "r1", "sourceId": "1", "destinationId": "3", "description": "POST /orders"}
                  ]}
                ],
                "softwareSystems": [
                  {"id": "2", "name": "Mapic", "properties": {"cmdb": "MAPIC"},
                   "containers": [
                     {"id": "3", "name": "App", "properties": {"external_name": "app"},
                      "relationships": [
                        {"id": "r2", "sourceId": "3", "destinationId": "6", "description": "POST /pay"}
                      ]}
                   ]},
                  {"id": "5", "name": "Billing", "properties": {"cmdb": "BILLING"},
                   "containers": [ {"id": "6", "name": "Pay", "properties": {"external_name": "pay"}} ]}
                ]
              },
              "views": {
                "dynamicViews": [
                  {"key": "checkout", "description": "Оформление", "elementId": "2",
                   "relationships": [{"id": "r1", "order": "1"}, {"id": "r2", "order": "2"}]}
                ]
              }
            }
            """;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private PipelineRunRepository pipelineRunRepository;
    private RawDataRefRepository rawDataRefRepository;
    private PipelineRunService pipelineRunService;
    private ProductServiceClient productServiceClient;
    private TransformerStage stage;

    @BeforeEach
    void setUp() {
        pipelineRunRepository = mock(PipelineRunRepository.class);
        rawDataRefRepository = mock(RawDataRefRepository.class);
        pipelineRunService = mock(PipelineRunService.class);
        productServiceClient = mock(ProductServiceClient.class);
        ModuleResolver moduleResolver = mock(ModuleResolver.class);
        when(moduleResolver.resolve(TYPE, "transformer")).thenReturn(StructurizrSequenceTransformer.MODULE_CODE);
        when(pipelineRunService.startStage(anyLong(), anyString(), any())).thenReturn(9L);
        when(pipelineRunService.isAlreadyFullyProcessed(anyString(), anyString(), anyLong())).thenReturn(false);

        PipelineRun run = new PipelineRun();
        run.setId(RUN_ID);
        run.setArtifactUid("MAPIC");
        run.setArtifactType(TYPE);
        run.setRawDataRefId(RAW_DATA_REF_ID);
        run.setBranch("design");
        run.setPayload("{\"docId\":1042}");
        when(pipelineRunRepository.findById(RUN_ID)).thenReturn(Optional.of(run));

        RawDataRef ref = new RawDataRef();
        ref.setId(RAW_DATA_REF_ID);
        ref.setRawContent(WORKSPACE.getBytes(StandardCharsets.UTF_8));
        when(rawDataRefRepository.findById(RAW_DATA_REF_ID)).thenReturn(Optional.of(ref));

        StructurizrSequenceTransformer transformer = new StructurizrSequenceTransformer(objectMapper,
                new StructurizrDynamicViewDecomposer(productServiceClient, objectMapper));
        stage = new TransformerStage(List.of(transformer), rawDataRefRepository, pipelineRunRepository,
                objectMapper, moduleResolver, pipelineRunService, mock(SourceSystemRepository.class));
        stage.init();
    }

    @Test
    @DisplayName("Недоступный поиск роняет transformer: ни снимка, ни draft_json")
    void unavailableSearchWritesNoDraft() {
        when(productServiceClient.searchMatchedOperations(anyList()))
                .thenThrow(new IllegalStateException("fdm-products недоступен"));
        when(pipelineRunService.saveNotices(anyLong(), anyList())).thenAnswer(invocation -> invocation.getArgument(1));

        assertThatThrownBy(() -> stage.execute(RUN_ID)).isInstanceOf(IllegalStateException.class);

        verify(pipelineRunRepository, never()).saveDraftJson(anyLong(), anyString());
        verify(rawDataRefRepository, never()).save(any());
    }

    @Test
    @DisplayName("Обычный прогон пишет в draft_json alias, branch, docId и дерево sequence")
    void writesTheTreeIntoDraftJson() throws Exception {
        when(productServiceClient.searchMatchedOperations(anyList())).thenReturn(List.of());
        when(pipelineRunService.saveNotices(anyLong(), anyList())).thenReturn(List.of());

        stage.execute(RUN_ID);

        ArgumentCaptor<String> draft = ArgumentCaptor.forClass(String.class);
        verify(pipelineRunRepository).saveDraftJson(eq(RUN_ID), draft.capture());
        JsonNode context = objectMapper.readTree(draft.getValue());
        assertThat(context.path("alias").asText()).isEqualTo("MAPIC");
        assertThat(context.path("branch").asText()).isEqualTo("design");
        assertThat(context.path("docId").asLong()).isEqualTo(1042L);
        JsonNode root = context.path("sequences").get(0).path("calls").get(0);
        assertThat(root.path("name").asText()).isEqualTo("/orders");
        assertThat(root.path("calls").get(0).path("name").asText()).isEqualTo("/pay");
        assertThat(root.path("calls").get(0).path("productAlias").asText()).isEqualTo("BILLING");
        assertThat(root.path("calls").get(0).path("match").path("status").asText()).isEqualTo("not_found");
    }
}
