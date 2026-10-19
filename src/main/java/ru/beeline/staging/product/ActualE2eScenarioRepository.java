/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.product;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class ActualE2eScenarioRepository {

    private static final String FETCH_ACTUAL_SCENARIO = """
            WITH cte_artifacts AS (
                SELECT
                    a.ext_uid, a.last_loaded_ref_id AS ref_id
                FROM staging.source_artifacts a
                JOIN staging.source_artifact_types t ON t.id=a.source_artifact_type_id
                JOIN staging.data_types dt ON dt.id=t.data_type_id
                WHERE a.ext_uid=?
                    AND dt.code=?
            ), cte_contexts AS (
                SELECT 
                    *
                FROM cte_artifacts a
                    JOIN staging.raw_data_contexts c ON c.raw_data_ref_id=a.ref_id
            )
            , cte_e2e AS (
                SELECT DISTINCT ON (v.ext_uid)
                    v.id as e2e_version_id, v.ext_uid, v.name,
                        v.json_data ->> 'description' AS description, b.ext_uid as bi_step_code
                FROM cte_contexts c
                    JOIN staging.e2e_scenario_versions v ON v.raw_data_context_id=c.id
                    LEFT JOIN staging.bi_step_versions b ON b.id=v.bi_step_version_id
                ORDER BY v.ext_uid, v.id DESC
            ), cte_operations AS (
                SELECT DISTINCT ON (v.ext_uid)
                    v.*, i.ext_uid AS interface_code,
                    v.json_data ->> 'type' AS type,
                    (v.json_data ->> 'rps')::numeric AS rps,
                    (v.json_data ->> 'latency')::numeric AS latency,
                    (v.json_data ->> 'error_rate')::numeric AS error_rate
                FROM cte_contexts c
                    JOIN staging.operation_versions v ON v.raw_data_context_id=c.id
                    LEFT JOIN staging.interface_versions i ON i.id=v.interface_version_id
                ORDER BY v.ext_uid, v.id DESC
            ), cte_api AS (
                SELECT DISTINCT ON (v.interface_id)
                    v.*, cv.ext_uid as container_code, p.ext_uid as product_code,
                    v.json_data ->> 'protocol' AS protocol
                FROM cte_contexts c
                    JOIN staging.interface_versions v ON v.raw_data_context_id=c.id
                    LEFT JOIN staging.container_versions cv ON cv.id=v.container_version_id
                    LEFT JOIN staging.product_versions p ON p.id=cv.product_version_id
                ORDER BY v.interface_id, v.id DESC
            ), cte_containers AS (
                SELECT DISTINCT ON (v.ext_uid)
                    v.*, p.ext_uid as product_code
                FROM cte_contexts c
                    JOIN staging.container_versions v ON v.raw_data_context_id=c.id
                    LEFT JOIN staging.product_versions p ON p.id=v.product_version_id
                ORDER BY v.ext_uid, v.id DESC
            ), cte_op_rel AS (
                SELECT DISTINCT ON (o.ext_uid, r.ext_uid, (v.json_data ->> 'call_order')::int)
                    v.operation_version_id,
                    v.related_operation_version_id,
                    (v.json_data ->> 'call_order')::int AS call_order,
                    v.json_data ->> 'stereotype' AS stereotype,
                    o.ext_uid AS operation_uid, r.ext_uid AS related_operation_uid
                FROM cte_contexts c
                    JOIN staging.operation_relation_versions v ON v.raw_data_context_id=c.id
                        LEFT JOIN staging.operation_versions o ON o.id=v.operation_version_id
                        LEFT JOIN staging.operation_versions r ON r.id=v.related_operation_version_id
                ORDER BY o.ext_uid, r.ext_uid, (v.json_data ->> 'call_order')::int, v.id DESC
            ), cte_products AS (
                SELECT DISTINCT ON (v.ext_uid)
                    v.*
                FROM cte_contexts c
                    JOIN staging.product_versions v ON v.raw_data_context_id=c.id
                ORDER BY v.ext_uid, v.id DESC
            )
            SELECT 
                jsonb_build_object(
                    'e2e', jsonb_build_object('uid', e2e.ext_uid,
                    'name', e2e.name,
                    'description', e2e.description,
                    'bi_step_code', e2e.bi_step_code
                    ),
                    'products', COALESCE((SELECT 
                        jsonb_agg(
                            jsonb_build_object(
                                'product_version_id',  p.id,
                                'name', p.name,
                                'code', p.ext_uid)) 
                        FROM cte_products p),'[]'::jsonb),
                    'containers', COALESCE((SELECT 		jsonb_agg(
                            jsonb_build_object(
                                'container_version_id', c.id,
                                'product_version_id', c.product_version_id,
                                'name', c.name,
                                'code', c.ext_uid,
                                'parent_product_cmdb', c.product_code)) 
                        FROM cte_containers c), '[]'::jsonb),
                    'interfaces', COALESCE((SELECT 		jsonb_agg(
                            jsonb_build_object(
                                'interface_version_id', c.id,
                                'container_version_id', c.container_version_id,
                                'name', c.name,
                                'code', c.ext_uid,
                                'protocol', c.protocol,
                                'parent_container_code', c.container_code,
                                'parent_product_cmdb', c.product_code ))
                        FROM cte_api c), '[]'::jsonb),
                    'operations', COALESCE((SELECT 		jsonb_agg(
                            jsonb_build_object(
                                'operation_version_id', c.id,
                                'interface_version_id', c.interface_version_id,
                                'name', c.name,
                                'type', c.type,
                                'uid', c.ext_uid,
                                'interface_code', c.interface_code,
                                'connection_operation_id', c.connection_operation_id,
                                'connection_interface_id', c.connection_interface_id,
                                'sla', jsonb_build_object( 
                                    'rps',c.rps,
                                    'latency', c.latency,
                                    'error_rate', c.error_rate))) 
                        FROM cte_operations c), '[]'::jsonb),
                    'operation_relations', COALESCE((SELECT 		jsonb_agg(
                            jsonb_build_object(
                                'operation_version_id', c.operation_version_id,
                                'operation_uid', c.operation_uid,
                                'call_order', c.call_order,
                                'stereotype', c.stereotype,
                                'related_operation_version_id', c.related_operation_version_id,
                                'related_operation_uid', c.related_operation_uid)) 
                        FROM cte_op_rel c), '[]'::jsonb)) AS result
            FROM cte_e2e e2e
            """;

    private static final String FETCH_ACTUAL_SCENARIOS_BY_VIEW = """
            WITH cte_artifacts AS (
                SELECT a.ext_uid, a.last_loaded_ref_id AS ref_id
                FROM staging.source_artifacts a
                JOIN staging.source_artifact_types t ON t.id=a.source_artifact_type_id
                JOIN staging.data_types dt ON dt.id=t.data_type_id
                WHERE a.ext_uid=?
                    AND dt.code=?
            ), cte_contexts AS (
                SELECT c.id, c.position -> 'secondary' ->> 'value' AS path
                FROM cte_artifacts a
                    JOIN staging.raw_data_contexts c ON c.raw_data_ref_id=a.ref_id
            ), cte_e2e AS (
                SELECT DISTINCT ON (v.ext_uid)
                    v.id AS e2e_version_id, v.ext_uid, v.name,
                    v.json_data ->> 'description' AS description, b.ext_uid AS bi_step_code,
                    c.path AS scenario_path
                FROM cte_contexts c
                    JOIN staging.e2e_scenario_versions v ON v.raw_data_context_id=c.id
                    LEFT JOIN staging.bi_step_versions b ON b.id=v.bi_step_version_id
                ORDER BY v.ext_uid, v.id DESC
            ), cte_op_rel AS (
                SELECT DISTINCT ON (e.ext_uid, o.ext_uid, r.ext_uid, (v.json_data ->> 'call_order')::int)
                    e.ext_uid AS e2e_uid,
                    v.operation_version_id,
                    v.related_operation_version_id,
                    (v.json_data ->> 'call_order')::int AS call_order,
                    v.json_data ->> 'stereotype' AS stereotype,
                    o.ext_uid AS operation_uid, r.ext_uid AS related_operation_uid
                FROM cte_e2e e
                    JOIN cte_contexts c ON e.scenario_path IS NOT NULL
                        AND left(c.path, length(e.scenario_path) + 1) = e.scenario_path || '.'
                    JOIN staging.operation_relation_versions v ON v.raw_data_context_id=c.id
                    LEFT JOIN staging.operation_versions o ON o.id=v.operation_version_id
                    LEFT JOIN staging.operation_versions r ON r.id=v.related_operation_version_id
                ORDER BY e.ext_uid, o.ext_uid, r.ext_uid, (v.json_data ->> 'call_order')::int, v.id DESC
            ), cte_scope AS (
                SELECT e2e_uid, operation_uid AS uid FROM cte_op_rel WHERE operation_uid IS NOT NULL
                UNION
                SELECT e2e_uid, related_operation_uid FROM cte_op_rel WHERE related_operation_uid IS NOT NULL
            ), cte_products AS (
                SELECT DISTINCT ON (v.ext_uid)
                    v.id, v.ext_uid, v.name
                FROM cte_contexts c
                    JOIN staging.product_versions v ON v.raw_data_context_id=c.id
                ORDER BY v.ext_uid, v.id DESC
            ), cte_containers AS (
                SELECT DISTINCT ON (v.ext_uid)
                    v.id, v.ext_uid, v.name, v.product_version_id, p.ext_uid AS product_code
                FROM cte_contexts c
                    JOIN staging.container_versions v ON v.raw_data_context_id=c.id
                    LEFT JOIN staging.product_versions p ON p.id=v.product_version_id
                ORDER BY v.ext_uid, v.id DESC
            ), cte_api AS (
                SELECT DISTINCT ON (v.interface_id)
                    v.id, v.interface_id, v.ext_uid, v.name, v.container_version_id,
                    cv.ext_uid AS container_code, p.ext_uid AS product_code,
                    v.json_data ->> 'protocol' AS protocol
                FROM cte_contexts c
                    JOIN staging.interface_versions v ON v.raw_data_context_id=c.id
                    LEFT JOIN staging.container_versions cv ON cv.id=v.container_version_id
                    LEFT JOIN staging.product_versions p ON p.id=cv.product_version_id
                ORDER BY v.interface_id, v.id DESC
            ), cte_operations AS (
                SELECT DISTINCT ON (v.ext_uid)
                    v.id, v.ext_uid, v.name,
                    v.json_data ->> 'type' AS type,
                    (v.json_data ->> 'rps')::numeric AS rps,
                    (v.json_data ->> 'latency')::numeric AS latency,
                    (v.json_data ->> 'error_rate')::numeric AS error_rate,
                    v.connection_operation_id, v.connection_interface_id,
                    i.interface_id AS interface_catalog_id, i.ext_uid AS interface_code
                FROM cte_contexts c
                    JOIN staging.operation_versions v ON v.raw_data_context_id=c.id
                    LEFT JOIN staging.interface_versions i ON i.id=v.interface_version_id
                ORDER BY v.ext_uid, v.id DESC
            ), cte_scope_operations AS (
                SELECT s.e2e_uid, o.*, a.id AS interface_version_id
                FROM cte_scope s
                    JOIN cte_operations o ON o.ext_uid=s.uid
                    LEFT JOIN cte_api a ON a.interface_id=o.interface_catalog_id
            ), cte_scope_api AS (
                SELECT DISTINCT so.e2e_uid, a.id, a.ext_uid, a.name, a.container_version_id,
                    a.container_code, a.product_code, a.protocol
                FROM cte_scope_operations so
                    JOIN cte_api a ON a.interface_id=so.interface_catalog_id
            ), cte_scope_containers AS (
                SELECT DISTINCT sa.e2e_uid, c.id, c.ext_uid, c.name, c.product_version_id, c.product_code
                FROM cte_scope_api sa
                    JOIN cte_containers c ON c.ext_uid=sa.container_code
            ), cte_scope_products AS (
                SELECT DISTINCT sc.e2e_uid, p.id, p.ext_uid, p.name
                FROM cte_scope_containers sc
                    JOIN cte_products p ON p.ext_uid=sc.product_code
            )
            SELECT
                jsonb_build_object(
                    'e2e', jsonb_build_object('uid', e2e.ext_uid,
                        'name', e2e.name,
                        'description', e2e.description,
                        'bi_step_code', e2e.bi_step_code),
                    'products', COALESCE((SELECT jsonb_agg(jsonb_build_object(
                                'product_version_id', p.id,
                                'name', p.name,
                                'code', p.ext_uid))
                        FROM cte_scope_products p WHERE p.e2e_uid=e2e.ext_uid), '[]'::jsonb),
                    'containers', COALESCE((SELECT jsonb_agg(jsonb_build_object(
                                'container_version_id', c.id,
                                'product_version_id', c.product_version_id,
                                'name', c.name,
                                'code', c.ext_uid,
                                'parent_product_cmdb', c.product_code))
                        FROM cte_scope_containers c WHERE c.e2e_uid=e2e.ext_uid), '[]'::jsonb),
                    'interfaces', COALESCE((SELECT jsonb_agg(jsonb_build_object(
                                'interface_version_id', a.id,
                                'container_version_id', a.container_version_id,
                                'name', a.name,
                                'code', a.ext_uid,
                                'protocol', a.protocol,
                                'parent_container_code', a.container_code,
                                'parent_product_cmdb', a.product_code))
                        FROM cte_scope_api a WHERE a.e2e_uid=e2e.ext_uid), '[]'::jsonb),
                    'operations', COALESCE((SELECT jsonb_agg(jsonb_build_object(
                                'operation_version_id', o.id,
                                'interface_version_id', o.interface_version_id,
                                'name', o.name,
                                'type', o.type,
                                'uid', o.ext_uid,
                                'interface_code', o.interface_code,
                                'connection_operation_id', o.connection_operation_id,
                                'connection_interface_id', o.connection_interface_id,
                                'sla', jsonb_build_object(
                                    'rps', o.rps,
                                    'latency', o.latency,
                                    'error_rate', o.error_rate)))
                        FROM cte_scope_operations o WHERE o.e2e_uid=e2e.ext_uid), '[]'::jsonb),
                    'operation_relations', COALESCE((SELECT jsonb_agg(jsonb_build_object(
                                'operation_version_id', r.operation_version_id,
                                'operation_uid', r.operation_uid,
                                'call_order', r.call_order,
                                'stereotype', r.stereotype,
                                'related_operation_version_id', r.related_operation_version_id,
                                'related_operation_uid', r.related_operation_uid))
                        FROM cte_op_rel r WHERE r.e2e_uid=e2e.ext_uid), '[]'::jsonb)) AS result
            FROM cte_e2e e2e
            ORDER BY e2e.e2e_version_id
            """;

    private final JdbcTemplate stagingJdbcTemplate;

    public ActualE2eScenarioRepository(@Qualifier("stagingJdbcTemplate") JdbcTemplate stagingJdbcTemplate) {
        this.stagingJdbcTemplate = stagingJdbcTemplate;
    }

    public String fetchActualScenarioRaw(String artifactUid, String artifactType) {
        List<String> rows = stagingJdbcTemplate.query(FETCH_ACTUAL_SCENARIO,
                (rs, rowNum) -> rs.getString("result"), artifactUid, artifactType);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Все e2e_scenario актуального ref артефакта, каждый со своими связями и сущностями. */
    public List<String> fetchActualScenariosByViewRaw(String artifactUid, String artifactType) {
        return stagingJdbcTemplate.query(FETCH_ACTUAL_SCENARIOS_BY_VIEW,
                (rs, rowNum) -> rs.getString("result"), artifactUid, artifactType);
    }
}
