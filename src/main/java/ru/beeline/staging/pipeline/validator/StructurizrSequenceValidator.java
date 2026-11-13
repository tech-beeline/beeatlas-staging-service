/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.validator;

import ru.beeline.staging.pipeline.StageContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.dto.notice.ValidateResult;
import ru.beeline.staging.pipeline.structurizr.StructurizrParsingUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Проверки workspace Structurizr перед разбором dynamic view в модель e2e (SFDM-4236): model и views,
 * workspace_cmdb, совпадение workspace_cmdb с artifactUid прогона и наличие dynamic view целевой системы.
 * Нет dynamic view целевой системы — warning, прогон не падает и корректно завершается без публикации.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StructurizrSequenceValidator implements ArtifactValidator {

    public static final String MODULE_CODE = "structurizr-sequence-validator";

    static final String INVALID_JSON = "structurizr-sequence.validation.invalid_json";
    static final String STRUCTURAL_MISSING_FIELD = "structurizr-sequence.validation.structural_missing_field";
    static final String MISSING_CMDB = "structurizr-sequence.validation.business_missing_cmdb";
    static final String CMDB_MISMATCH = "structurizr-sequence.validation.cmdb_artifact_uid_mismatch";
    static final String TARGET_SYSTEM_MISSING = "structurizr-sequence.validation.mapping_external_reference_error";
    static final String NO_DYNAMIC_VIEWS = "structurizr-sequence.validation.no_dynamic_views";

    private final ObjectMapper objectMapper;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() {
        return "Validates a Structurizr workspace: model, views, workspace_cmdb equal to the run artifactUid; "
                + "missing dynamic views of the target system are a warning, not a hard failure";
    }

    @Override
    public ValidateResult validate(String artifactUid, String rawContent, StageContext context) throws Exception {
        List<ArtifactNotice> notices = new ArrayList<>();
        JsonNode root;
        try {
            root = objectMapper.readTree(rawContent);
        } catch (Exception e) {
            notices.add(error(INVALID_JSON, "Документ не является JSON workspace Structurizr", "/",
                    Map.of("reason", "Документ не является JSON workspace Structurizr")));
            return ValidateResult.of(notices);
        }
        if (root == null || !root.isObject()
                || root.path("model").isMissingNode() || root.path("views").isMissingNode()) {
            notices.add(error(STRUCTURAL_MISSING_FIELD, "workspace.json is missing model or views", "/",
                    Map.of("reason", "В workspace нет model или views")));
            return ValidateResult.of(notices);
        }

        String cmdb = StructurizrParsingUtils.workspaceCmdb(root);
        if (cmdb == null || cmdb.isBlank()) {
            notices.add(error(MISSING_CMDB, "model.properties.workspace_cmdb is missing",
                    "/model/properties/workspace_cmdb", Map.of("reason", "Не заполнен model.properties.workspace_cmdb")));
            return ValidateResult.of(notices);
        }
        if (!sameAlias(cmdb, artifactUid)) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("reason", "workspace_cmdb=" + cmdb.trim() + " не совпадает с artifactUid=" + artifactUid);
            details.put("workspaceCmdb", cmdb.trim());
            details.put("artifactUid", artifactUid);
            notices.add(error(CMDB_MISMATCH, "workspace_cmdb does not match the run artifactUid",
                    "/model/properties/workspace_cmdb", details));
            return ValidateResult.of(notices);
        }

        JsonNode targetSystem = StructurizrParsingUtils.targetSoftwareSystem(root, cmdb);
        if (targetSystem == null) {
            notices.add(error(TARGET_SYSTEM_MISSING, "No softwareSystem with identifier=" + cmdb,
                    "/model/softwareSystems", Map.of("reason", "В model.softwareSystems нет системы " + cmdb)));
            return ValidateResult.of(notices);
        }
        String targetSystemId = StructurizrParsingUtils.textOrNull(targetSystem, "id");

        JsonNode dynamicViews = root.path("views").path("dynamicViews");
        Set<String> seenKeys = new HashSet<>();
        int targetViews = 0;
        int idx = 0;
        for (JsonNode dynamicView : dynamicViews) {
            String pointer = "/views/dynamicViews/" + idx;
            idx++;

            String elementId = StructurizrParsingUtils.textOrNull(dynamicView, "elementId");
            if (targetSystemId == null || !targetSystemId.equals(elementId)) {
                continue;
            }
            targetViews++;

            String key = StructurizrParsingUtils.textOrNull(dynamicView, "key");
            if (key == null || key.isBlank()) {
                notices.add(warning("structurizr-sequence.validation.missing_dynamic_view_key",
                        "dynamicView.key is missing", Map.of("pointer", pointer)));
            } else if (!seenKeys.add(key)) {
                notices.add(warning("structurizr-sequence.validation.duplicate_key",
                        "dynamicView.key is not unique within the workspace", Map.of("key", key, "pointer", pointer)));
            }

            JsonNode relationships = dynamicView.path("relationships");
            if (!relationships.isArray() || relationships.isEmpty()) {
                notices.add(warning("structurizr-sequence.validation.empty_relationships",
                        "dynamicView has no relationships", Map.of("key", String.valueOf(key), "pointer", pointer)));
            }
        }

        if (targetViews == 0) {
            notices.add(warning(NO_DYNAMIC_VIEWS, "No dynamic view of the target software system",
                    Map.of("reason", "В views.dynamicViews нет диаграмм системы " + cmdb,
                            "pointer", "/views/dynamicViews")));
            log.info("structurizr-sequence: no dynamic views of {} for uid={} — прогон продолжится без сценариев",
                    cmdb, artifactUid);
            return ValidateResult.of(notices);
        }

        log.info("structurizr-sequence validation for uid={}: targetDynamicViews={}, notices={}",
                artifactUid, targetViews, notices.size());
        return notices.isEmpty() ? ValidateResult.empty() : ValidateResult.of(notices);
    }

    static boolean sameAlias(String workspaceCmdb, String artifactUid) {
        return workspaceCmdb != null && artifactUid != null
                && workspaceCmdb.trim().toLowerCase(Locale.ROOT).equals(artifactUid.trim().toLowerCase(Locale.ROOT));
    }

    private ArtifactNotice error(String code, String message, String pointer, Map<String, Object> details) {
        return new ArtifactNotice(null, null, code, "error", "validation",
                null, null, null, null, message, toJson(details), pointer, null, null, null);
    }

    private ArtifactNotice warning(String code, String message, Map<String, Object> details) {
        return new ArtifactNotice(null, null, code, "warning", "validation",
                null, null, null, null, message, toJson(details), null, null, null, null);
    }

    private String toJson(Map<String, Object> map) {
        try {
            return objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            return "{}";
        }
    }
}
