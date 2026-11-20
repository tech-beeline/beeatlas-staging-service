/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.sparx;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.beeline.staging.sparx.dto.SourceMetricRow;

import java.util.List;

@Slf4j
@Repository
public class SparxSourceMetricRepository {

    private static final String FIND_ALL = """
            SELECT DISTINCT
                o.object_id                  AS object_id,
                o.ea_guid                    AS ea_guid,
                o.name                       AS name,
                o.alias                      AS alias,
                o.stereotype                 AS stereotype,
                o.object_type                AS object_type,
                COALESCE(NULLIF(BTRIM(o.alias), ''), o.ea_guid) AS source_uid,
                BTRIM(prop.value)            AS api_metric_template,
                comp.name                    AS component_name,
                comp.alias                   AS component_alias,
                pkg.name                     AS package_name,
                parent_pkg.name              AS parent_package_name
            FROM t_object o
                JOIN t_objectproperties prop
                  ON prop.object_id = o.object_id
                LEFT JOIN t_object comp
                  ON comp.object_id = o.parentid
                LEFT JOIN t_package pkg
                  ON pkg.package_id = o.package_id
                LEFT JOIN t_package parent_pkg
                  ON parent_pkg.package_id = pkg.parent_id
            WHERE prop.property = 'api-metric-template'
              AND prop.value IS NOT NULL
              AND BTRIM(prop.value) <> ''
            ORDER BY o.object_id
            """;

    private final JdbcTemplate sparxJdbcTemplate;

    public SparxSourceMetricRepository(
            @Autowired(required = false) @Qualifier("sparxJdbcTemplate") JdbcTemplate sparxJdbcTemplate) {
        this.sparxJdbcTemplate = sparxJdbcTemplate;
    }

    public List<SourceMetricRow> findAll() {
        if (sparxJdbcTemplate == null) {
            throw new IllegalStateException(
                    "Sparx EA datasource is not configured (staging.sparx.datasource.url is empty)");
        }
        return sparxJdbcTemplate.query(FIND_ALL, SparxSourceMetricRepository::mapRow);
    }

    private static SourceMetricRow mapRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return SourceMetricRow.builder()
                .objectId(rs.getLong("object_id"))
                .eaGuid(rs.getString("ea_guid"))
                .name(rs.getString("name"))
                .alias(rs.getString("alias"))
                .stereotype(rs.getString("stereotype"))
                .objectType(rs.getString("object_type"))
                .uid(rs.getString("source_uid"))
                .apiMetricTemplate(rs.getString("api_metric_template"))
                .contextComponentName(rs.getString("component_name"))
                .contextComponentAlias(rs.getString("component_alias"))
                .contextPackageName(rs.getString("package_name"))
                .contextParentPackageName(rs.getString("parent_package_name"))
                .build();
    }
}
