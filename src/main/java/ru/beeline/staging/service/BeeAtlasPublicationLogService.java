/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.beeline.staging.domain.BeeAtlasPublicationLog;
import ru.beeline.staging.repository.BeeAtlasPublicationLogRepository;

import java.util.List;

@Service
@RequiredArgsConstructor
public class BeeAtlasPublicationLogService {

    private final BeeAtlasPublicationLogRepository repository;

    @Transactional
    public BeeAtlasPublicationLog insert(BeeAtlasPublicationLog entry) {
        return repository.save(entry);
    }

    @Transactional(readOnly = true)
    public List<BeeAtlasPublicationLog> findHistory(String artifactType, String artifactUid) {
        return repository.findByArtifactTypeAndArtifactUidOrderByPublishedAtAscIdAsc(artifactType, artifactUid);
    }
}
