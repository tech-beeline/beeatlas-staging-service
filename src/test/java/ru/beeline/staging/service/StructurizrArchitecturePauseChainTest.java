package ru.beeline.staging.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import ru.beeline.staging.config.PipelineExecutors;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.PipelineStageLog;
import ru.beeline.staging.pipeline.PipelineDefinitions;
import ru.beeline.staging.pipeline.exec.ArtifactPipelineStage;
import ru.beeline.staging.pipeline.exec.ManualStage;
import ru.beeline.staging.pipeline.exec.PreAdapterStage;
import ru.beeline.staging.pipeline.manual.ManualOperations;
import ru.beeline.staging.pipeline.manual.StructurizrArchitectureManualOperations;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.PipelineStageLogRepository;
import ru.beeline.staging.repository.RawDataRefRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SFDM-4267: прогон structurizr-architecture после saver встаёт на паузу, publisher до apply не вызывается.
 */
class StructurizrArchitecturePauseChainTest {

    private static final long RUN_ID = 4267L;
    private static final String TYPE = "structurizr-architecture";

    private PipelineRunRepository runRepository;
    private PipelineStageLogRepository stageLogRepository;
    private ArtifactPipelineStage publisher;
    private PipelineExecutionService service;
    private PipelineRun run;

    @BeforeEach
    void setUp() {
        runRepository = mock(PipelineRunRepository.class);
        stageLogRepository = mock(PipelineStageLogRepository.class);
        PipelineRunService pipelineRunService = mock(PipelineRunService.class);
        when(pipelineRunService.startStage(anyLong(), anyString(), any())).thenReturn(5L);

        RawDataRefRepository rawDataRefRepository = mock(RawDataRefRepository.class);
        when(rawDataRefRepository.findById(anyLong())).thenReturn(Optional.empty());
        ManualOperations manualOperations = new ManualOperations(List.of(
                new StructurizrArchitectureManualOperations(runRepository, rawDataRefRepository, new ObjectMapper())));
        ReflectionTestUtils.invokeMethod(manualOperations, "init");
        ManualStage manualStage = new ManualStage(new PipelineDefinitions(), manualOperations, pipelineRunService,
                runRepository);

        publisher = mock(ArtifactPipelineStage.class);
        when(publisher.stageName()).thenReturn("publisher");

        List<Runnable> queued = new ArrayList<>();
        Executor recording = queued::add;
        service = new PipelineExecutionService(pipelineRunService, runRepository, stageLogRepository,
                mock(PreAdapterStage.class), List.of(manualStage, publisher), mock(SourceArtefactService.class),
                new SimpleMeterRegistry(), new PipelineExecutors(recording, recording, Map.of()), new ObjectMapper());
        service.init();

        run = new PipelineRun();
        run.setId(RUN_ID);
        run.setArtifactUid("MAPIC");
        run.setArtifactType(TYPE);
        run.setRawDataRefId(1L);
        run.setStatus("saving");
        when(runRepository.findById(RUN_ID)).thenAnswer(invocation -> Optional.of(run));
        when(runRepository.claim(eq(RUN_ID), anyString(), any(), any())).thenReturn(1);
        doAnswer(invocation -> {
            run.setStatus(invocation.getArgument(1));
            return null;
        }).when(runRepository).pause(eq(RUN_ID), anyString());
    }

    @Test
    @DisplayName("После saver прогон встаёт в awaiting_review и publisher до apply не вызывается")
    void pausesAfterSaverWithoutPublishing() throws Exception {
        when(stageLogRepository.findByRunIdOrderByStartedAt(RUN_ID))
                .thenReturn(completed("adapter", "validator", "transformer", "saver"));

        service.runArtifactChain(RUN_ID, TYPE);

        verify(runRepository).pause(RUN_ID, PipelineDefinitions.PAUSE_STATUS);
        verify(publisher, never()).execute(anyLong());
    }

    @Test
    @DisplayName("После apply цепочка проходит manual и вызывает publisher")
    void applyReachesPublisher() throws Exception {
        run.setStatus("applying");
        when(stageLogRepository.findByRunIdOrderByStartedAt(RUN_ID))
                .thenReturn(completed("adapter", "validator", "transformer", "saver"));

        service.runArtifactChain(RUN_ID, TYPE);

        verify(runRepository, never()).pause(anyLong(), anyString());
        verify(publisher).execute(RUN_ID);
    }

    private static List<PipelineStageLog> completed(String... stages) {
        List<PipelineStageLog> logs = new ArrayList<>();
        for (String stage : stages) {
            PipelineStageLog log = new PipelineStageLog();
            log.setRunId(RUN_ID);
            log.setStageName(stage);
            log.setStatus("completed");
            logs.add(log);
        }
        return logs;
    }
}
