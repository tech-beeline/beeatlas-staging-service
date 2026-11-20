/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.beeline.staging.domain.BeeAtlasPublicationLog;
import ru.beeline.staging.repository.BeeAtlasPublicationLogRepository;

import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class BeeAtlasPublicationLogService {

    private final BeeAtlasPublicationLogRepository repository;

    @Transactional
    public BeeAtlasPublicationLog insert(BeeAtlasPublicationLog entry) {
        BeeAtlasPublicationLog saved = repository.save(entry);
        log.info("BeeAtlas publication log written: id={} type={} uid={} runId={} sourceBranch={} targetBranch={}",
                saved.getId(), saved.getArtifactType(), saved.getArtifactUid(), saved.getPipelineRunId(),
                saved.getSourceBranch(), saved.getTargetBranch());
        return saved;
    }

    @Transactional(readOnly = true)
    public List<BeeAtlasPublicationLog> findHistory(String artifactType, String artifactUid) {
        return repository.findByArtifactTypeAndArtifactUidOrderByPublishedAtAscIdAsc(artifactType, artifactUid);
    }

    @Transactional(readOnly = true)
    public Optional<BeeAtlasPublicationLog> findLatestInBranch(
            String artifactType, String artifactUid, String branch) {
        return repository.findLatestInBranch(artifactType, artifactUid, branch);
    }
}
