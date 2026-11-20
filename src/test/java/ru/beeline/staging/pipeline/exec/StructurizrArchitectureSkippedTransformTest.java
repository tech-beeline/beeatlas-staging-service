package ru.beeline.staging.pipeline.exec;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.RawDataRef;
import ru.beeline.staging.dto.notice.TransformResult;
import ru.beeline.staging.pipeline.manual.ManualOperations;
import ru.beeline.staging.pipeline.manual.StructurizrArchitectureManualOperations;
import ru.beeline.staging.pipeline.transformer.ArtifactTransformer;
import ru.beeline.staging.pipeline.transformer.StructurizrArchitectureSnapshot;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.RawDataRefRepository;
import ru.beeline.staging.repository.SourceSystemRepository;
import ru.beeline.staging.service.ModuleResolver;
import ru.beeline.staging.service.PipelineRunService;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SFDM-4267: пропуск transformer из-за неизменного content_hash не обнуляет technologies контейнера —
 * пауза показывает дерево из снимка, который уже лежит на raw_data_ref.
 */
class StructurizrArchitectureSkippedTransformTest {

    private static final long RUN_ID = 4267L;
    private static final long RAW_DATA_REF_ID = 77L;
    private static final String TYPE = "structurizr-architecture";
    private static final String MODULE = "structurizr-architecture-transformer";

    @Test
    @DisplayName("Пропуск transformer оставляет technologies контейнера в снимке и в дереве паузы")
    void skippedTransformKeepsContainerTechnologies() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        PipelineRunRepository pipelineRunRepository = mock(PipelineRunRepository.class);
        RawDataRefRepository rawDataRefRepository = mock(RawDataRefRepository.class);
        PipelineRunService pipelineRunService = mock(PipelineRunService.class);
        ModuleResolver moduleResolver = mock(ModuleResolver.class);
        ArtifactTransformer transformer = mock(ArtifactTransformer.class);
        when(transformer.moduleCode()).thenReturn(MODULE);
        when(moduleResolver.resolve(TYPE, "transformer")).thenReturn(MODULE);
        when(pipelineRunService.startStage(anyLong(), anyString(), any())).thenReturn(3L);
        when(pipelineRunService.isAlreadyFullyProcessed(anyString(), anyString(), anyLong())).thenReturn(true);
        // повторный transform на пропуске контекста паузы не даёт и снимок не трогает
        when(transformer.transform(anyString(), anyString(), any()))
                .thenReturn(TransformResult.of(new StructurizrArchitectureSnapshot(), List.of()));

        PipelineRun run = new PipelineRun();
        run.setId(RUN_ID);
        run.setArtifactUid("MAPIC");
        run.setArtifactType(TYPE);
        run.setRawDataRefId(RAW_DATA_REF_ID);
        run.setStatus("awaiting_review");
        when(pipelineRunRepository.findById(RUN_ID)).thenReturn(Optional.of(run));

        String snapshotJson = objectMapper.writeValueAsString(snapshotWithJava());
        RawDataRef ref = new RawDataRef();
        ref.setId(RAW_DATA_REF_ID);
        ref.setRawContent("{}".getBytes(StandardCharsets.UTF_8));
        ref.setCanonicalSnapshotJson(snapshotJson);
        when(rawDataRefRepository.findById(RAW_DATA_REF_ID)).thenReturn(Optional.of(ref));

        TransformerStage stage = new TransformerStage(List.of(transformer), rawDataRefRepository,
                pipelineRunRepository, objectMapper, moduleResolver, pipelineRunService,
                mock(SourceSystemRepository.class));
        stage.init();
        stage.execute(RUN_ID);

        verify(rawDataRefRepository, never()).save(any());
        assertThat(ref.getCanonicalSnapshotJson()).isEqualTo(snapshotJson);

        ManualOperations manualOperations = new ManualOperations(List.of(
                new StructurizrArchitectureManualOperations(pipelineRunRepository, rawDataRefRepository, objectMapper)));
        ReflectionTestUtils.invokeMethod(manualOperations, "init");
        JsonNode technologies = manualOperations.pauseContext(TYPE, RUN_ID)
                .path("containers").get(0).path("technologies");
        assertThat(technologies).hasSize(1);
        assertThat(technologies.get(0).path("id").asLong()).isEqualTo(18L);
        assertThat(technologies.get(0).path("label").asText()).isEqualTo("Java");
    }

    private static StructurizrArchitectureSnapshot snapshotWithJava() {
        StructurizrArchitectureSnapshot.TechnologyDraft java = new StructurizrArchitectureSnapshot.TechnologyDraft();
        java.setId(18L);
        java.setLabel("Java");
        StructurizrArchitectureSnapshot.ContainerDraft app = new StructurizrArchitectureSnapshot.ContainerDraft();
        app.setCode("app.MAPIC");
        app.setTechnologies(List.of(java));
        StructurizrArchitectureSnapshot snapshot = new StructurizrArchitectureSnapshot();
        snapshot.setContainers(List.of(app));
        snapshot.setTechnologies(List.of(java));
        return snapshot;
    }
}
