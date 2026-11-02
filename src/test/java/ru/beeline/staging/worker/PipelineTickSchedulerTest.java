package ru.beeline.staging.worker;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import ru.beeline.staging.domain.Configuration;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.repository.ConfigurationRepository;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.service.PipelineExecutionService;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PipelineTickSchedulerTest {

    private static final long CONFIG_ID = 11L;
    private static final long SCAN_ID = 3039804L;

    private ConfigurationRepository configurationRepository;
    private PipelineRunRepository pipelineRunRepository;
    private PipelineExecutionService pipelineExecutionService;
    private PipelineTickScheduler scheduler;
    private Configuration config;

    @BeforeEach
    void setUp() {
        configurationRepository = mock(ConfigurationRepository.class);
        pipelineRunRepository = mock(PipelineRunRepository.class);
        pipelineExecutionService = mock(PipelineExecutionService.class);
        scheduler = new PipelineTickScheduler(configurationRepository, pipelineRunRepository, pipelineExecutionService);
        ReflectionTestUtils.setField(scheduler, "stuckScanThresholdMinutes", 120);

        config = new Configuration();
        config.setId(CONFIG_ID);
        when(configurationRepository.findByIsActiveTrueAndScheduleIntervalSecondsIsNotNull()).thenReturn(List.of(config));
    }

    private static PipelineRun scan(LocalDateTime startedAt) {
        PipelineRun scan = new PipelineRun();
        scan.setId(SCAN_ID);
        scan.setConfigurationId(CONFIG_ID);
        scan.setStatus("scanning");
        scan.setStartedAt(startedAt);
        return scan;
    }

    @Test
    @DisplayName("Зависший скан закрывается как failed до запуска нового — иначе индекс не даст создать скан")
    void failsStuckScanBeforeStartingNewOne() {
        when(pipelineRunRepository.findAllActiveScans()).thenReturn(List.of(scan(LocalDateTime.now().minusHours(3))));

        scheduler.tick();

        verify(pipelineRunRepository).markFailed(eq(SCAN_ID), startsWith("Scan stuck"),
                eq(PipelineTickScheduler.STUCK_SCAN_STAGE));
        verify(pipelineExecutionService).submitScan(config);
    }

    @Test
    @DisplayName("Идущий скан не трогаем и новый не запускаем")
    void keepsRunningScan() {
        when(pipelineRunRepository.findAllActiveScans()).thenReturn(List.of(scan(LocalDateTime.now().minusMinutes(5))));

        scheduler.tick();

        verify(pipelineRunRepository, never()).markFailed(anyLong(), anyString(), anyString());
        verify(pipelineExecutionService, never()).submitScan(config);
    }

    @Test
    @DisplayName("Ручной скан: отменённый скан не считается идущим")
    void cancelledScanIsNotRunning() {
        when(pipelineRunRepository.findTopByConfigurationIdAndArtifactUidIsNullAndStatusNotInOrderByStartedAtDesc(
                CONFIG_ID, List.of("completed", "failed", "cancelled"))).thenReturn(Optional.empty());

        assertThat(scheduler.isAlreadyRunning(config)).isFalse();
    }
}
