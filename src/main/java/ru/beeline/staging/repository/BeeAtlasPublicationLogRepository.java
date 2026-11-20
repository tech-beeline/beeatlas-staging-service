/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.beeline.staging.domain.BeeAtlasPublicationLog;

import java.util.List;
import java.util.Optional;

public interface BeeAtlasPublicationLogRepository extends JpaRepository<BeeAtlasPublicationLog, Long> {

    List<BeeAtlasPublicationLog> findByArtifactTypeAndArtifactUidOrderByPublishedAtAscIdAsc(
            String artifactType, String artifactUid);

    @Query(value = """
            SELECT *
              FROM staging.beeatlas_publication_log
             WHERE artifact_type = :artifactType
               AND artifact_uid = :artifactUid
               AND lower(target_branch) = lower(:branch)
             ORDER BY published_at DESC, id DESC
             LIMIT 1
            """, nativeQuery = true)
    Optional<BeeAtlasPublicationLog> findLatestInBranch(
            @Param("artifactType") String artifactType,
            @Param("artifactUid") String artifactUid,
            @Param("branch") String branch);
}
