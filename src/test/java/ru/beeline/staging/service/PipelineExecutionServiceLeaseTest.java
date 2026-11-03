package ru.beeline.staging.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.beeline.staging.config.PipelineExecutors;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.PipelineStageLog;
import ru.beeline.staging.pipeline.exec.ArtifactPipelineStage;
import ru.beeline.staging.pipeline.exec.PreAdapterStage;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.PipelineStageLogRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PipelineExecutionServiceLeaseTest {

    private static final long RUN_ID = 816683L;

    private PipelineRunRepository      runRepository;
    private PipelineStageLogRepository stageLogRepository;
    private ArtifactPipelineStage      publisher;
    private List<Runnable>             queued;
    private PipelineExecutionService   service;

    @BeforeEach
    void setUp() {
        runRepository = mock(PipelineRunRepository.class);
        stageLogRepository = mock(PipelineStageLogRepository.class);
        publisher = mock(ArtifactPipelineStage.class);
        when(publisher.stageName()).thenReturn("publisher");

        queued = new ArrayList<>();
        Executor recording = queued::add;
        PipelineExecutors executors = new PipelineExecutors(recording, recording, Map.of());

        service = new PipelineExecutionService(mock(PipelineRunService.class), runRepository, stageLogRepository,
                mock(PreAdapterStage.class), List.of(publisher), mock(SourceArtefactService.class),
                new SimpleMeterRegistry(), executors, new ObjectMapper());
        service.init();
    }

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("??????????????, ???????????????? ???? ??????????, ?????????????????? lease ??? apply ???? ???????? ?????? ??????????????????")
    void pausedChainReleasesLease() throws Exception {
        when(runRepository.claim(eq(RUN_ID), anyString(), any(), any())).thenReturn(1);
        when(stageLogRepository.findByRunIdOrderByStartedAt(RUN_ID)).thenReturn(
                completed("adapter", "validator", "transformer", "saver", "manual"));
        when(runRepository.findById(RUN_ID)).thenReturn(Optional.of(run("awaiting_review")));

        service.runArtifactChain(RUN_ID, "usecase");

        verify(runRepository).releaseLease(RUN_ID, (String) ReflectionTestUtils.getField(service, "ownerId"));
        verify(publisher, never()).execute(anyLong());
    }

    @Test
    @DisplayName("???? ?????????????????????? ?????????????? lease ???? ??????????????")
    void unclaimedChainKeepsForeignLease() {
        when(runRepository.claim(eq(RUN_ID), anyString(), any(), any())).thenReturn(0);

        service.runArtifactChain(RUN_ID, "usecase");

        verify(runRepository, never()).releaseLease(anyLong(), anyString());
    }

    @Test
    @DisplayName("???????????? ???????????????????? ?????????????? ???????????? ?? ?????? ???????????? ?????????? ??????????????")
    void dispatchesAfterCommitInsideTransaction() {
        TransactionSynchronizationManager.initSynchronization();

        service.submitArtifactChain(RUN_ID, "usecase", "usecase");
        assertThat(queued).isEmpty();

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertThat(queued).hasSize(1);
    }

    @Test
    @DisplayName("?????? ???????????????????? ?????????????? ???????????? ?? ?????? ??????????")
    void dispatchesImmediatelyWithoutTransaction() {
        service.submitArtifactChain(RUN_ID, "usecase", "usecase");

        assertThat(queued).hasSize(1);
    }

    private static PipelineRun run(String status) {
        PipelineRun run = new PipelineRun();
        run.setId(RUN_ID);
        run.setStatus(status);
        return run;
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
