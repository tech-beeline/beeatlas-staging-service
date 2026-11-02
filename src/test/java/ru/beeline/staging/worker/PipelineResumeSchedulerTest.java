package ru.beeline.staging.worker;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import ru.beeline.staging.domain.Configuration;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.repository.ConfigurationRepository;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.service.PipelineExecutionService;
import ru.beeline.staging.service.PipelineRunService;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PipelineResumeSchedulerTest {

    private static final long RUN_ID = 42L;

    private PipelineRunRepository      pipelineRunRepository;
    private ConfigurationRepository    configurationRepository;
    private PipelineExecutionService   pipelineExecutionService;
    private PipelineResumeScheduler    scheduler;

    @BeforeEach
    void setUp() {
        pipelineRunRepository = mock(PipelineRunRepository.class);
        configurationRepository = mock(ConfigurationRepository.class);
        pipelineExecutionService = mock(PipelineExecutionService.class);
        scheduler = new PipelineResumeScheduler(pipelineRunRepository, configurationRepository,
                pipelineExecutionService, mock(PipelineRunService.class));
    }

    @Test
    @DisplayName("artifact-run с configuration_id = NULL возобновляется без обращения к findById(null)")
    void resumesArtifactRunWithoutConfiguration() {
        PipelineRun run = run("metric-queries", "beeatlas", null);
        when(pipelineRunRepository.findResumeCandidates(any(LocalDateTime.class), any(Pageable.class)))
                .thenReturn(List.of(run));

        scheduler.resumeInterrupted();

        verifyNoInteractions(configurationRepository);
        verify(pipelineExecutionService).submitArtifactChain(RUN_ID, "metric-queries", null);
        verify(pipelineExecutionService, never()).submitResumeScan(any(), any());
    }

    @Test
    @DisplayName("scan-run без configuration_id пропускается без исключения")
    void skipsScanRunWithoutConfiguration() {
        PipelineRun run = run("e2e-sequence", null, null);
        when(pipelineRunRepository.findResumeCandidates(any(LocalDateTime.class), any(Pageable.class)))
                .thenReturn(List.of(run));

        scheduler.resumeInterrupted();

        verifyNoInteractions(configurationRepository);
        verify(pipelineExecutionService, never()).submitResumeScan(any(), any());
        verify(pipelineExecutionService, never()).submitArtifactChain(any(), any(), any());
    }

    @Test
    @DisplayName("artifact-run с отсутствующей строкой configuration возобновляется без configCode")
    void resumesArtifactRunWhenConfigurationRowMissing() {
        PipelineRun run = run("metric-queries", "beeatlas", 5L);
        when(pipelineRunRepository.findResumeCandidates(any(LocalDateTime.class), any(Pageable.class)))
                .thenReturn(List.of(run));
        when(configurationRepository.findById(5L)).thenReturn(Optional.empty());

        scheduler.resumeInterrupted();

        verify(configurationRepository).findById(5L);
        verify(pipelineExecutionService).submitArtifactChain(RUN_ID, "metric-queries", null);
    }

    @Test
    @DisplayName("run с существующей configuration возобновляется с её code")
    void resumesRunWithConfiguration() {
        PipelineRun run = run("metric-queries", "beeatlas", 5L);
        Configuration configuration = new Configuration();
        configuration.setId(5L);
        configuration.setCode("metric-queries-default");
        when(pipelineRunRepository.findResumeCandidates(any(LocalDateTime.class), any(Pageable.class)))
                .thenReturn(List.of(run));
        when(configurationRepository.findById(5L)).thenReturn(Optional.of(configuration));

        scheduler.resumeInterrupted();

        verify(pipelineExecutionService).submitArtifactChain(RUN_ID, "metric-queries", "metric-queries-default");
    }

    private static PipelineRun run(String artifactType, String artifactUid, Long configurationId) {
        PipelineRun run = new PipelineRun();
        run.setId(RUN_ID);
        run.setStatus("loading");
        run.setArtifactType(artifactType);
        run.setArtifactUid(artifactUid);
        run.setConfigurationId(configurationId);
        return run;
    }
}
