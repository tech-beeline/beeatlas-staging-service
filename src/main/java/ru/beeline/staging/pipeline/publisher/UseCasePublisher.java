/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.publisher;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.client.ProjectClient;
import ru.beeline.staging.domain.BeeAtlasPublicationLog;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertRequest;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertResponse;
import ru.beeline.staging.dto.usecase.UseCaseDraft;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.UseCaseCanonicalRepository;
import ru.beeline.staging.repository.UseCaseCanonicalRepository.UseCaseVersionRow;
import ru.beeline.staging.service.BeeAtlasPublicationLogService;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;

@Slf4j
@Component
@RequiredArgsConstructor
public class UseCasePublisher implements ArtifactPublisher {

    public static final String MODULE_CODE = "usecase-publisher";
    public static final String ARTIFACT_TYPE = "usecase";

    private final PipelineRunRepository pipelineRunRepository;
    private final UseCaseCanonicalRepository canonicalRepository;
    private final ProjectClient projectClient;
    private final UseCasePublishRequestMapper requestMapper;
    private final BeeAtlasPublicationLogService publicationLogService;
    private final ObjectMapper objectMapper;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() {
        return "Publishes the UseCase with its operations and their architecture links to project-backend";
    }

    @Override
    public Map<String, Object> publish(String artifactUid, String artifactType, long rawDataRefId, Long runId)
            throws Exception {
        UseCasePublishRequestMapper.projectIdOf(artifactUid);

        PipelineRun run = pipelineRunRepository.findById(runId).orElse(null);
        String draftJson = run == null ? null : run.getDraftJson();
        if (draftJson == null || draftJson.isBlank()) {
            return skipped(artifactUid, "noDraftJson", "у запуска нет draft_json");
        }
        UseCaseVersionRow version = canonicalRepository.findVersionByRunId(runId).orElse(null);
        if (version == null) {
            return skipped(artifactUid, "noUseCaseVersion", "для запуска не записана версия UseCase");
        }

        return publishToBranch(runId, version.branchName(), null, run.getCreatedByUserId()).summary();
    }

    /**
     * Общая публикация канона прогона на переданную ветку карточки UC.
     * После успеха project-backend пишет строку журнала. branch_name версии не меняет.
     */
    public UseCasePublishResult publishToBranch(
            Long runId,
            String targetBranch,
            String sourceBranch,
            Integer createdByUserId) throws Exception {
        PipelineRun run = pipelineRunRepository.findById(runId)
                .orElseThrow(() -> new NoSuchElementException("PipelineRun not found: " + runId));
        String artifactUid = run.getArtifactUid();
        int projectId = UseCasePublishRequestMapper.projectIdOf(artifactUid);

        String draftJson = run.getDraftJson();
        if (draftJson == null || draftJson.isBlank()) {
            throw new IllegalStateException("у запуска нет draft_json");
        }
        UseCaseVersionRow version = canonicalRepository.findVersionByRunId(runId)
                .orElseThrow(() -> new IllegalStateException("для запуска не записана версия UseCase"));
        if (run.getRawDataRefId() == null) {
            throw new IllegalStateException("у запуска нет raw_data_ref_id");
        }

        UseCaseDraft draft = objectMapper.readValue(draftJson, UseCaseDraft.class);
        ProjectUseCaseUpsertRequest request = requestMapper.map(draft, version,
                canonicalRepository.findSteps(version.id()));
        ProjectUseCaseUpsertResponse response = projectClient.upsertUseCase(projectId, targetBranch, request);

        BeeAtlasPublicationLog journalEntry = writeJournal(
                runId,
                journalArtifactUid(artifactUid),
                sourceBranch,
                targetBranch,
                createdByUserId,
                LocalDateTime.now(),
                run.getRawDataRefId());

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("published", true);
        summary.put("projectId", projectId);
        summary.put("useCaseId", response == null ? null : response.id());
        summary.put("operations", request.reqOperations().size());
        summary.put("steps", request.useCaseCall().size());
        log.info("stage=publisher, module={}, uid={} — use case опубликован в project: {}",
                MODULE_CODE, artifactUid, summary);
        return new UseCasePublishResult(summary, journalEntry);
    }

    static String journalArtifactUid(String artifactUid) {
        int dot = artifactUid == null ? -1 : artifactUid.indexOf('.');
        if (dot <= 0 || dot >= artifactUid.length() - 1) {
            return artifactUid;
        }
        try {
            int projectId = Integer.parseInt(artifactUid.substring(0, dot));
            if (projectId > 0) {
                return artifactUid.substring(dot + 1);
            }
        } catch (NumberFormatException ignored) {
        }
        return artifactUid;
    }

    private BeeAtlasPublicationLog writeJournal(
            Long runId,
            String artifactUid,
            String sourceBranch,
            String targetBranch,
            Integer createdByUserId,
            LocalDateTime publishedAt,
            long rawDataRefId) {
        BeeAtlasPublicationLog entry = new BeeAtlasPublicationLog();
        entry.setPipelineRunId(runId);
        entry.setArtifactType(ARTIFACT_TYPE);
        entry.setArtifactUid(artifactUid);
        entry.setSourceBranch(blankToNull(sourceBranch));
        entry.setTargetBranch(targetBranch);
        entry.setCreatedByUserId(createdByUserId);
        entry.setPublishedAt(publishedAt);
        entry.setRawDataRefId(rawDataRefId);
        return publicationLogService.insert(entry);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private Map<String, Object> skipped(String artifactUid, String reasonFlag, String reason) {
        log.warn("stage=publisher, module={}, uid={} — публикация пропущена: {}", MODULE_CODE, artifactUid, reason);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("published", false);
        summary.put(reasonFlag, true);
        summary.put("reason", reason);
        return summary;
    }

    public record UseCasePublishResult(Map<String, Object> summary, BeeAtlasPublicationLog journalEntry) {}
}
