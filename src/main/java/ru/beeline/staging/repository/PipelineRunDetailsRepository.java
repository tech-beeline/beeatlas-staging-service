/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.beeline.staging.dto.rundetails.PipelineRunDetails;
import ru.beeline.staging.dto.rundetails.PipelineStageLogDto;
import ru.beeline.staging.dto.rundetails.StageDurations;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class PipelineRunDetailsRepository {

    private static final String SELECT_RUN_DETAILS = """
           SELECT
                r.id AS run_id,
                COALESCE(r.parent_run_id, r.id) AS scan_run_id,
                r.artifact_uid,
                sa.name AS artifact_name,
                r.artifact_type,
                r.status,
                s.name AS source_name,
                r.started_at,
                r.execution_started_at,
                r.completed_at,
                r.raw_data_ref_id,
                b.id AS batch,
                COALESCE((
                    SELECT jsonb_agg(jsonb_build_object(
                        'id', l.id,
                        'stageName', l.stage_name,
                        'status', l.status,
                        'inputData', l.input_data,
                        'outputData', l.output_data,
                        'summaryJson', l.summary_json,
                        'startedAt', l.started_at,
                        'completedAt', l.completed_at,
                        'failureReason', l.failure_reason
                    ) ORDER BY l.started_at)
                    FROM staging.pipeline_stage_logs l
                    WHERE l.run_id = r.id
                ), '[]'::jsonb) AS stages
            FROM staging.pipeline_runs r
                JOIN staging.configurations c ON c.id = r.configuration_id
                JOIN staging.source_systems s ON s.id = c.source_system_id
				JOIN staging.data_types t ON t.code=r.artifact_type
				JOIN staging.source_artifact_types sat ON sat.data_type_id=t.id
                LEFT JOIN staging.artifact_batches b
                    ON b.artifact_uid = r.artifact_uid AND b.artifact_type = r.artifact_type AND b.is_current = true
                LEFT JOIN staging.source_artifacts sa ON sa.ext_uid = r.artifact_uid
					AND sa.source_artifact_type_id=sat.id
            WHERE r.id = ?
            """;

    private static final String SELECT_RUNS = """
            SELECT
                r.id AS run_id,
                COALESCE(r.parent_run_id, r.id) AS scan_run_id,
                r.artifact_uid,
                (SELECT sa.name
                    FROM staging.source_artifacts sa
                        JOIN staging.source_artifact_types sat ON sat.id = sa.source_artifact_type_id
                        JOIN staging.data_types t ON t.id = sat.data_type_id
                    WHERE sa.ext_uid = r.artifact_uid AND t.code = r.artifact_type
                    LIMIT 1) AS artifact_name,
                r.artifact_type,
                r.status,
                s.name AS source_name,
                r.started_at,
                r.execution_started_at,
                r.completed_at,
                r.raw_data_ref_id,
                b.id AS batch,
                COALESCE((
                    SELECT jsonb_agg(jsonb_build_object(
                        'id', l.id,
                        'stageName', l.stage_name,
                        'status', l.status,
                        'inputData', l.input_data,
                        'outputData', l.output_data,
                        'summaryJson', l.summary_json,
                        'startedAt', l.started_at,
                        'completedAt', l.completed_at,
                        'failureReason', l.failure_reason
                    ) ORDER BY l.started_at)
                    FROM staging.pipeline_stage_logs l
                    WHERE l.run_id = r.id
                ), '[]'::jsonb) AS stages
            FROM staging.pipeline_runs r
                LEFT JOIN staging.configurations c ON c.id = r.configuration_id
                LEFT JOIN staging.source_systems s ON s.id = c.source_system_id
                LEFT JOIN staging.artifact_batches b
                    ON b.artifact_uid = r.artifact_uid AND b.artifact_type = r.artifact_type AND b.is_current = true
            """;

    private static final String SELECT_USER_RUNS = SELECT_RUNS + """
            WHERE r.created_by_user_id = ?
              AND (CAST(? AS text) IS NULL OR lower(r.artifact_type) = lower(CAST(? AS text)))
            ORDER BY r.started_at DESC, r.id DESC
            LIMIT ? OFFSET ?
            """;

    private static final String SELECT_ARTIFACT_RUNS = SELECT_RUNS + """
            WHERE lower(r.artifact_uid) = lower(?)
              AND (CAST(? AS text) IS NULL OR lower(r.artifact_type) = lower(CAST(? AS text)))
            ORDER BY r.started_at DESC, r.id DESC
            LIMIT ? OFFSET ?
            """;

    private final JdbcTemplate stagingJdbcTemplate;
    private final ObjectMapper objectMapper;

    public PipelineRunDetailsRepository(@Qualifier("stagingJdbcTemplate") JdbcTemplate stagingJdbcTemplate,
                                         ObjectMapper objectMapper) {
        this.stagingJdbcTemplate = stagingJdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public Optional<PipelineRunDetails> findById(Long runId) {
        return stagingJdbcTemplate.query(SELECT_RUN_DETAILS, this::mapDetails, runId).stream().findFirst();
    }

    public List<PipelineRunDetails> findByCreatedByUserId(Integer userId, String artifactType, int limit, int offset) {
        return stagingJdbcTemplate.query(SELECT_USER_RUNS, this::mapDetails,
                userId, artifactType, artifactType, limit, offset);
    }

    public List<PipelineRunDetails> findByArtifactUid(String artifactUid, String artifactType, int limit, int offset) {
        return stagingJdbcTemplate.query(SELECT_ARTIFACT_RUNS, this::mapDetails,
                artifactUid, artifactType, artifactType, limit, offset);
    }

    private PipelineRunDetails mapDetails(ResultSet rs, int rowNum) throws SQLException {
        LocalDateTime completedAt = rs.getTimestamp("completed_at") != null
                ? rs.getTimestamp("completed_at").toLocalDateTime() : null;
        List<PipelineStageLogDto> stages = parseStages(rs.getString("stages"));
        return new PipelineRunDetails(
                rs.getLong("run_id"),
                rs.getLong("scan_run_id"),
                rs.getString("artifact_uid"),
                rs.getString("artifact_name"),
                rs.getString("artifact_type"),
                rs.getString("status"),
                rs.getString("source_name"),
                rs.getTimestamp("started_at").toLocalDateTime(),
                rs.getTimestamp("execution_started_at") != null ? rs.getTimestamp("execution_started_at").toLocalDateTime() : null,
                completedAt,
                StageDurations.sumMs(stages, completedAt != null, LocalDateTime.now()),
                (Long) rs.getObject("raw_data_ref_id"),
                rs.getObject("batch") != null ? rs.getLong("batch") : null,
                stages);
    }

    private List<PipelineStageLogDto> parseStages(String stagesJson) {
        if (stagesJson == null) {
            return List.of();
        }
        try {
            return objectMapper.readValue(stagesJson, objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, PipelineStageLogDto.class));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse stages JSON: " + stagesJson, e);
        }
    }
}
