/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.worker;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.beeline.staging.domain.Configuration;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.repository.ConfigurationRepository;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.service.PipelineExecutionService;
import ru.beeline.staging.service.PipelineRunService;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Slf4j
@Component
@RequiredArgsConstructor
public class PipelineResumeScheduler {

    private static final int CANDIDATE_BATCH_SIZE = 50;

    private final PipelineRunRepository    pipelineRunRepository;
    private final ConfigurationRepository  configurationRepository;
    private final PipelineExecutionService pipelineExecutionService;
    private final PipelineRunService       pipelineRunService;

    @Value("${staging.recovery.max-auto-retries:3}")
    private int maxAutoRetries;

    @Value("${staging.recovery.max-resume-attempts:12}")
    private int maxResumeAttempts;

    @Scheduled(fixedDelayString = "${staging.executor.resume-poll-interval-ms:5000}")
    public void resumeInterrupted() {
        List<PipelineRun> candidates = pipelineRunRepository.findResumeCandidates(
                LocalDateTime.now(), PageRequest.of(0, CANDIDATE_BATCH_SIZE));

        for (PipelineRun run : candidates) {
            Long configurationId = run.getConfigurationId();
            Optional<Configuration> config = configurationId == null
                    ? Optional.empty()
                    : configurationRepository.findById(configurationId);
            if (config.isEmpty()) {
                if (run.getArtifactUid() == null) {
                    log.warn("Scan run {} has no resolvable configurationId={} — cannot resume",
                            run.getId(), configurationId);
                    continue;
                }
                log.warn("Artifact run {} has no resolvable configurationId={} — resuming without config code",
                        run.getId(), configurationId);
                pipelineExecutionService.submitArtifactChain(run.getId(), run.getArtifactType(), null);
                continue;
            }
            if (run.getArtifactUid() == null) {
                pipelineExecutionService.submitResumeScan(run, config.get());
            } else {
                pipelineExecutionService.submitArtifactChain(run.getId(), run.getArtifactType(), config.get().getCode());
            }
        }
    }

    @Scheduled(fixedDelayString = "${staging.recovery.stall-check-interval-ms:60000}")
    public void failStalledRuns() {
        List<PipelineRun> stalled = pipelineRunRepository.findStalled(
                maxResumeAttempts, LocalDateTime.now(), PageRequest.of(0, CANDIDATE_BATCH_SIZE));

        for (PipelineRun run : stalled) {
            try {
                pipelineRunService.failStalledRun(run.getId(), run.getResumeCount(), maxAutoRetries);
            } catch (Exception e) {
                log.warn("Stall watchdog could not terminate pipelineRunId={}", run.getId(), e);
            }
        }
    }

    @Scheduled(fixedDelayString = "${staging.recovery.check-interval-ms:300000}")
    public void autoRetryFailedRuns() {
        List<PipelineRun> retryable = pipelineRunRepository.findFailedRetryable(
                maxAutoRetries, PageRequest.of(0, CANDIDATE_BATCH_SIZE));

        for (PipelineRun run : retryable) {
            try {
                if (pipelineRunService.retryFailedRun(run.getId())) {
                    log.info("Auto-retrying pipelineRunId={} (attempt {}/{})",
                            run.getId(), run.getRetryCount() + 1, maxAutoRetries);
                }
            } catch (Exception e) {
                log.warn("Auto-retry failed to requeue pipelineRunId={}", run.getId(), e);
            }
        }
    }
}
