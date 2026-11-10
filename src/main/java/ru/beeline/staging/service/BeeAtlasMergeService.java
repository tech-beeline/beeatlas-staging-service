package ru.beeline.staging.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import ru.beeline.staging.domain.BeeAtlasPublicationLog;
import ru.beeline.staging.dto.beeatlas.BeeAtlasMergeRequest;
import ru.beeline.staging.dto.beeatlas.BeeAtlasPublicationResponse;
import ru.beeline.staging.pipeline.publisher.StructurizrArchitecturePublisher;
import ru.beeline.staging.pipeline.publisher.UseCasePublisher;

import java.util.NoSuchElementException;

@Slf4j
@Service
@RequiredArgsConstructor
public class BeeAtlasMergeService {

    public static final String UNSUPPORTED_ARTIFACT_TYPE = "Тип артефакта не поддерживает мердж";
    public static final String MISSING_ARTIFACT_UID = "Не передан идентификатор артефакта";
    public static final String BRANCHES_REQUIRED = "Ветка-источник и ветка назначения обязательны";
    public static final String BRANCH_TOO_LONG = "Поле branch длиннее 64 символов";
    public static final String BRANCHES_SAME = "Ветка-источник и ветка назначения совпадают";
    public static final String SOURCE_NOT_FOUND = "Нет успешной публикации артефакта в ветку-источник";

    private static final int MAX_BRANCH_LENGTH = 64;
    private static final String TYPE_ARCHITECTURE = "structurizr-architecture";
    private static final String TYPE_USECASE = "usecase";

    private final BeeAtlasPublicationLogService publicationLogService;
    private final StructurizrArchitecturePublisher architecturePublisher;
    private final UseCasePublisher useCasePublisher;

    public BeeAtlasPublicationResponse merge(BeeAtlasMergeRequest request, Integer createdByUserId)
            throws Exception {
        String artifactType = request == null ? null : request.artifactType();
        String artifactUid = request == null ? null : request.artifactUid();
        String sourceBranch = request == null ? null : request.sourceBranch();
        String targetBranch = request == null ? null : request.targetBranch();

        if (artifactType == null || artifactType.isBlank()
                || (!TYPE_ARCHITECTURE.equals(artifactType) && !TYPE_USECASE.equals(artifactType))) {
            throw new IllegalArgumentException(UNSUPPORTED_ARTIFACT_TYPE);
        }
        if (artifactUid == null || artifactUid.isBlank()) {
            throw new IllegalArgumentException(MISSING_ARTIFACT_UID);
        }
        if (sourceBranch == null || sourceBranch.isBlank() || targetBranch == null || targetBranch.isBlank()) {
            throw new IllegalArgumentException(BRANCHES_REQUIRED);
        }
        String source = sourceBranch.trim();
        String target = targetBranch.trim();
        if (source.length() > MAX_BRANCH_LENGTH || target.length() > MAX_BRANCH_LENGTH) {
            throw new IllegalArgumentException(BRANCH_TOO_LONG);
        }
        if (source.equalsIgnoreCase(target)) {
            throw new IllegalArgumentException(BRANCHES_SAME);
        }

        BeeAtlasPublicationLog latest = publicationLogService
                .findLatestInBranch(artifactType, artifactUid, source)
                .orElseThrow(() -> new NoSuchElementException(SOURCE_NOT_FOUND));

        log.info("BeeAtlas merge started: type={} uid={} {} → {} sourceLogId={} runId={} userId={}",
                artifactType, artifactUid, source, target, latest.getId(), latest.getPipelineRunId(),
                createdByUserId);

        BeeAtlasPublicationLog written = switch (artifactType) {
            case TYPE_ARCHITECTURE -> architecturePublisher
                    .publishToBranch(latest.getRawDataRefId(), latest.getPipelineRunId(), target, source,
                            createdByUserId)
                    .journalEntry();
            case TYPE_USECASE -> useCasePublisher
                    .publishToBranch(latest.getPipelineRunId(), target, source, createdByUserId)
                    .journalEntry();
            default -> throw new IllegalArgumentException(UNSUPPORTED_ARTIFACT_TYPE);
        };

        log.info("BeeAtlas merge completed: type={} uid={} {} → {} journalId={}",
                artifactType, artifactUid, source, target, written.getId());
        return toResponse(written);
    }

    private static BeeAtlasPublicationResponse toResponse(BeeAtlasPublicationLog entry) {
        return new BeeAtlasPublicationResponse(
                entry.getId(),
                entry.getPipelineRunId(),
                entry.getArtifactType(),
                entry.getArtifactUid(),
                blankToNull(entry.getSourceBranch()),
                entry.getTargetBranch(),
                entry.getCreatedByUserId(),
                entry.getPublishedAt(),
                entry.getRawDataRefId());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
