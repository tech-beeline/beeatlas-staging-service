/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.beeline.staging.config.PipelineExecutors;
import ru.beeline.staging.domain.Configuration;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.PipelineStageLog;
import ru.beeline.staging.exception.PipelineRunCancelledException;
import ru.beeline.staging.pipeline.PipelineDefinitions;
import ru.beeline.staging.pipeline.exec.ArtifactPipelineStage;
import ru.beeline.staging.pipeline.exec.PreAdapterStage;
import ru.beeline.staging.pipeline.preadapter.ArtifactPreAdapter;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.PipelineStageLogRepository;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class PipelineExecutionService {

    private final PipelineRunService          pipelineRunService;
    private final PipelineRunRepository       pipelineRunRepository;
    private final PipelineStageLogRepository  pipelineStageLogRepository;
    private final PreAdapterStage             preAdapterStage;
    private final List<ArtifactPipelineStage> stages;
    private final SourceArtefactService       sourceArtefactService;
    private final MeterRegistry               meterRegistry;
    private final PipelineExecutors            pipelineExecutors;
    private final ObjectMapper                objectMapper;

    private static final int BLOCKED_SAMPLE_SIZE = 20;
    private static final Set<String> PAUSED_STATUSES = Set.of("awaiting_review", "reviewing");

    @Value("${staging.executor.lease-duration-ms:300000}")
    private long leaseDurationMs;

    private Map<String, ArtifactPipelineStage> stageByName;
    private String ownerId;

    @PostConstruct
    void init() {
        stageByName = stages.stream().collect(Collectors.toMap(ArtifactPipelineStage::stageName, s -> s));
        String host = System.getenv().getOrDefault("HOSTNAME", "local");
        ownerId = host + "-" + UUID.randomUUID();
        log.info("PipelineExecutionService ownerId={}", ownerId);
    }

    public void submitScan(Configuration config) {
        dispatch(pipelineExecutors.scan(), "scan for configId=" + config.getId(), () -> runScan(config));
    }

    public void submitResumeScan(PipelineRun scan, Configuration config) {
        dispatch(pipelineExecutors.scan(), "resume scan runId=" + scan.getId(), () -> resumeScan(scan, config));
    }

    public void submitArtifactChain(Long runId, String artifactType, String configCode) {
        // Inside a transaction the run row (or its new status) is not visible to the worker's claim()
        // until commit — dispatching earlier makes the claim miss and leaves the run to the resume poller.
        afterCommit(() -> dispatch(pipelineExecutors.artifact(configCode), "artifact chain runId=" + runId,
                () -> runArtifactChain(runId, artifactType)));
    }

    void runScan(Configuration config) {
        PipelineRun scan = createScanRun(config);
        if (scan == null) return;
        if (!claim(scan.getId())) {
            log.warn("Could not claim newly created scan run {} for configId={} — unexpected", scan.getId(), config.getId());
            return;
        }
        executeScan(scan, config);
    }

    void resumeScan(PipelineRun scan, Configuration config) {
        if (!claim(scan.getId())) {
            log.debug("Scan run {} already claimed elsewhere, skipping", scan.getId());
            return;
        }
        executeScan(scan, config);
    }

    void runArtifactChain(Long runId, String artifactType) {
        if (!claim(runId)) {
            log.debug("Run {} already claimed elsewhere, skipping", runId);
            return;
        }

        Set<String> completedStages = completedStagesOf(runId);
        for (String stageName : PipelineDefinitions.STAGE_ORDER) {
            if ("pre-adapter".equals(stageName) || completedStages.contains(stageName)) continue;
            if (isPausedForReview(runId)) {
                log.info("Run {} is paused for review — chain waits before stage {}", runId, stageName);
                // A held lease would make the chain submitted by apply skip its claim and wait for lease expiry.
                pipelineRunRepository.releaseLease(runId, ownerId);
                return;
            }
            if (!executeStageWithMetrics(stageName, runId, artifactType)) return;
        }
    }

    private void executeScan(PipelineRun scan, Configuration config) {
        PreAdapterStage.ScanOutcome outcome = tryScan(scan, config);
        if (outcome == null) return;

        try {
            List<ArtifactPreAdapter.FoundArtifact> found = outcome.found();
            List<String> uids = found.stream().map(ArtifactPreAdapter.FoundArtifact::uid).toList();
            List<PipelineRunService.ChildOutcome> outcomes = pipelineRunService.finishScanWithChildren(
                    scan.getId(), outcome.stageLogId(), String.join(",", uids), Map.of("foundCount", found.size()),
                    config.getArtifactType(), config.getId(), scan.getBatchId(), uids);

            pipelineRunService.snapshotChildRunIds(scan.getId(), outcomes.stream()
                    .filter(PipelineRunService.ChildOutcome::ownedByThisScan)
                    .map(o -> o.run().getId())
                    .toList());

            recordDispositions(scan, config, outcome.stageLogId(), outcomes);
            dispatchChildren(scan, config, found, outcomes);
        } catch (Throwable t) {
            log.error("Scan runId={} failed after the pre-adapter stage for configId={}",
                    scan.getId(), config.getId(), t);
            pipelineRunService.failStage(outcome.stageLogId(), scan.getId(), preAdapterStage.stageName(),
                    rootMessageOf(t));
            ensureRunMarkedFailed(scan.getId(), preAdapterStage.stageName(), t);
        }
    }

    private void recordDispositions(PipelineRun scan, Configuration config, Long stageLogId,
                                     List<PipelineRunService.ChildOutcome> outcomes) {
        Map<PipelineRunService.Disposition, List<PipelineRunService.ChildOutcome>> byDisposition =
                outcomes.stream().collect(Collectors.groupingBy(PipelineRunService.ChildOutcome::disposition));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("foundCount", outcomes.size());
        for (PipelineRunService.Disposition disposition : PipelineRunService.Disposition.values()) {
            summary.put(disposition.name().toLowerCase() + "Count",
                    byDisposition.getOrDefault(disposition, List.of()).size());
        }

        List<PipelineRunService.ChildOutcome> blocked =
                byDisposition.getOrDefault(PipelineRunService.Disposition.BLOCKED, List.of());
        if (!blocked.isEmpty()) {

            List<Long> sample = blocked.stream().limit(BLOCKED_SAMPLE_SIZE).map(o -> o.run().getId()).toList();
            summary.put("blockedRunIdsSample", sample);
            log.warn("configId={} scanRunId={}: {} artifact(s) skipped — failed and out of auto-retries. "
                            + "Full list: GET /admin/pipeline-runs/blocked?artifactType={}. First {}: {}",
                    config.getId(), scan.getId(), blocked.size(), config.getArtifactType(), sample.size(),
                    blocked.stream().limit(BLOCKED_SAMPLE_SIZE)
                            .map(o -> o.artifactUid() + "(run=" + o.run().getId() + ")").toList());
            meterRegistry.counter("staging_pipeline_artifacts_blocked_total",
                    "artifact_type", config.getArtifactType()).increment(blocked.size());
        }

        pipelineRunService.updateStageSummary(stageLogId, summary);
    }

    private void dispatch(Executor executor, String description, Runnable task) {
        executor.execute(() -> {
            try {
                task.run();
            } catch (Throwable t) {
 
                log.error("Unhandled throwable running {}", description, t);
            }
        });
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    private PipelineRun createScanRun(Configuration config) {
        try {
            return pipelineRunService.createRun(
                    null, config.getArtifactType(), config.getId(), UUID.randomUUID().toString(), null);
        } catch (DataIntegrityViolationException e) {
            log.warn("Skip configId={} — an active scan for this configuration already exists "
                    + "(another instance started it or an unfinished scan holds the slot): {}",
                    config.getId(), e.getMostSpecificCause().getMessage());
            return null;
        }
    }

    private PreAdapterStage.ScanOutcome tryScan(PipelineRun scan, Configuration config) {
        try {
            return preAdapterStage.scan(scan, config);
        } catch (Throwable t) {
            log.warn("Scan failed for configId={}, scanRunId={}", config.getId(), scan.getId(), t);
            ensureRunMarkedFailed(scan.getId(), preAdapterStage.stageName(), t);
            return null;
        }
    }

    private static String rootMessageOf(Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getMessage() != null ? cause.getMessage() : cause.getClass().getName();
    }

    private void dispatchChildren(PipelineRun scan, Configuration config,
                                   List<ArtifactPreAdapter.FoundArtifact> found,
                                   List<PipelineRunService.ChildOutcome> outcomes) {
        for (int i = 0; i < found.size(); i++) {
            ArtifactPreAdapter.FoundArtifact item = found.get(i);
            PipelineRunService.ChildOutcome child = outcomes.get(i);
            sourceArtefactService.recordSeen(config, item.uid(), scan.getId(), child.run().getId(), artifactNameOf(item));
            if (child.ownedByThisScan()) {
                persistArtifactMetadata(child.run().getId(), item);
                submitArtifactChain(child.run().getId(), config.getArtifactType(), config.getCode());
            }
        }
    }

    private void persistArtifactMetadata(Long runId, ArtifactPreAdapter.FoundArtifact item) {
        if (item.metadata() == null || item.metadata().isEmpty()) return;
        try {
            pipelineRunService.setPayload(runId, objectMapper.writeValueAsString(item.metadata()));
        } catch (Exception e) {
            log.warn("Failed to persist pre-adapter metadata into payload for runId={} uid={}",
                    runId, item.uid(), e);
        }
    }

    private Set<String> completedStagesOf(Long runId) {
        return pipelineStageLogRepository.findByRunIdOrderByStartedAt(runId).stream()
                .filter(l -> "completed".equals(l.getStatus()))
                .map(PipelineStageLog::getStageName)
                .collect(Collectors.toSet());
    }

    private boolean executeStageWithMetrics(String stageName, Long runId, String artifactType) {
        ArtifactPipelineStage stage = stageByName.get(stageName);
        Timer.Sample sample = Timer.start(meterRegistry);
        String status = "completed";
        try {
            stage.execute(runId);
            return true;
        } catch (PipelineRunCancelledException e) {
            status = "cancelled";
            log.info("Run {} is cancelled — chain stopped before stage {}", runId, stageName);
            return false;
        } catch (Throwable t) {
            status = "failed";
            log.warn("Stage {} failed for runId={}", stageName, runId, t);
            meterRegistry.counter("staging_pipeline_errors_total", "stage", stageName, "artifact_type", artifactType).increment();
            ensureRunMarkedFailed(runId, stageName, t);
            return false;
        } finally {
            sample.stop(Timer.builder("staging_pipeline_stage_duration_seconds")
                    .tag("stage", stageName)
                    .tag("artifact_type", artifactType)
                    .tag("status", status)
                    .register(meterRegistry));
        }
    }

    private void ensureRunMarkedFailed(Long runId, String stageName, Throwable t) {
        PipelineRun run = pipelineRunRepository.findById(runId).orElse(null);
        if (run == null || "failed".equals(run.getStatus()) || "completed".equals(run.getStatus())
                || "cancelled".equals(run.getStatus())) return;
        pipelineRunRepository.markFailed(runId, rootMessageOf(t), stageName);
        pipelineRunRepository.incrementRetryCount(runId);
    }

    private boolean isPausedForReview(Long runId) {
        return pipelineRunRepository.findById(runId)
                .map(run -> PAUSED_STATUSES.contains(run.getStatus()))
                .orElse(false);
    }

    private boolean claim(Long runId) {
        LocalDateTime now = LocalDateTime.now();
        int updated = pipelineRunRepository.claim(runId, ownerId, now.plus(Duration.ofMillis(leaseDurationMs)), now);
        return updated == 1;
    }

    private static String artifactNameOf(ArtifactPreAdapter.FoundArtifact item) {
        Map<String, Object> meta = item.metadata();
        if (meta == null) return null;
        Object nameObj = meta.get("name");
        if (nameObj == null) nameObj = meta.get("productName");
        return nameObj != null ? nameObj.toString() : null;
    }
}
