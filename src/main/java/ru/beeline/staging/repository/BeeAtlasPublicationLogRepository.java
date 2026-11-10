/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.beeline.staging.domain.BeeAtlasPublicationLog;

import java.util.List;

public interface BeeAtlasPublicationLogRepository extends JpaRepository<BeeAtlasPublicationLog, Long> {

    List<BeeAtlasPublicationLog> findByArtifactTypeAndArtifactUidOrderByPublishedAtAscIdAsc(
            String artifactType, String artifactUid);
}
