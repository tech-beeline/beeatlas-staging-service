/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.publisher;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.client.ProjectClient;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertRequest;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertResponse;
import ru.beeline.staging.dto.usecase.UseCaseDraft;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.UseCaseCanonicalRepository;
import ru.beeline.staging.repository.UseCaseCanonicalRepository.UseCaseVersionRow;

import java.util.LinkedHashMap;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class UseCasePublisher implements ArtifactPublisher {

    public static final String MODULE_CODE = "usecase-publisher";

    private final PipelineRunRepository       pipelineRunRepository;
    private final UseCaseCanonicalRepository  canonicalRepository;
    private final ProjectClient               projectClient;
    private final UseCasePublishRequestMapper requestMapper;
    private final ObjectMapper                objectMapper;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() {
        return "Publishes the UseCase with its operations and their architecture links to project-backend";
    }

    @Override
    public Map<String, Object> publish(String artifactUid, String artifactType, long rawDataRefId, Long runId)
            throws Exception {
        int projectId = UseCasePublishRequestMapper.projectIdOf(artifactUid);

        String draftJson = pipelineRunRepository.findById(runId).map(PipelineRun::getDraftJson).orElse(null);
        if (draftJson == null || draftJson.isBlank()) {
            return skipped(artifactUid, "noDraftJson", "у запуска нет draft_json");
        }
        UseCaseVersionRow version = canonicalRepository.findVersionByRunId(runId).orElse(null);
        if (version == null) {
            return skipped(artifactUid, "noUseCaseVersion", "для запуска не записана версия UseCase");
        }

        UseCaseDraft draft = objectMapper.readValue(draftJson, UseCaseDraft.class);
        ProjectUseCaseUpsertRequest request = requestMapper.map(draft, version,
                canonicalRepository.findSteps(version.id()));
        ProjectUseCaseUpsertResponse response = projectClient.upsertUseCase(projectId, version.branchName(), request);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("published", true);
        summary.put("projectId", projectId);
        summary.put("useCaseId", response == null ? null : response.id());
        summary.put("operations", request.reqOperations().size());
        summary.put("steps", request.useCaseCall().size());
        log.info("stage=publisher, module={}, uid={} — use case опубликован в project: {}",
                MODULE_CODE, artifactUid, summary);
        return summary;
    }

    private Map<String, Object> skipped(String artifactUid, String reasonFlag, String reason) {
        log.warn("stage=publisher, module={}, uid={} — публикация пропущена: {}", MODULE_CODE, artifactUid, reason);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("published", false);
        summary.put(reasonFlag, true);
        summary.put("reason", reason);
        return summary;
    }
}
