/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "beeatlas_publication_log", schema = "staging")
public class BeeAtlasPublicationLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pipeline_run_id", nullable = false)
    private Long pipelineRunId;

    @Column(name = "artifact_type", nullable = false)
    private String artifactType;

    @Column(name = "artifact_uid", nullable = false)
    private String artifactUid;

    @Column(name = "source_branch", length = 64)
    private String sourceBranch;

    @Column(name = "target_branch", nullable = false, length = 64)
    private String targetBranch;

    @Column(name = "created_by_user_id")
    private Integer createdByUserId;

    @Column(name = "published_at", nullable = false)
    private LocalDateTime publishedAt;

    @Column(name = "raw_data_ref_id", nullable = false)
    private Long rawDataRefId;
}
