package ru.beeline.staging.pipeline.validator;

import ru.beeline.staging.pipeline.StageContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.dto.notice.ValidateResult;
import ru.beeline.staging.grafana.GrafanaPanelTraversal;
import ru.beeline.staging.grafana.GrafanaPanelTraversal.PanelNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

@Slf4j
@Component
@RequiredArgsConstructor
public class MetricQueriesValidator implements ArtifactValidator {

    public static final String MODULE_CODE = "metric-queries-validator";

    private static final Set<String> TARGET_REF_IDS = Set.of("A75", "A95", "B", "C", "E4xx");
    private static final Set<String> KNOWN_DATASOURCE_TYPES = Set.of("prometheus", "elasticsearch", "opensearch", "grafana");
    private static final Set<String> ALLOWED_ENTITY_TYPES =
            Set.of("product", "container", "interface", "object", "discovered-interface");
    private static final Pattern GRAFANA_DASHBOARD_URL = Pattern.compile("/d(?:-solo)?/[^/]+");
    private static final Pattern ABSOLUTE_HTTP_URL = Pattern.compile("(?i)^https?://\\S+$");

    private final ObjectMapper objectMapper;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() {
        return "Validates sourceMetadata (sourceMetric URL) and the grafanaDashboard section (dashboard JSON structure, panels[0] targets)";
    }

    @Override
    public ValidateResult validate(String artifactUid, String rawContent, StageContext context) throws Exception {
        JsonNode root = objectMapper.readTree(rawContent);
        JsonNode dashboardWrapper = root.path("grafanaDashboard");
        List<ArtifactNotice> notices = new ArrayList<>();

        JsonNode sourceMetadata = root.has("sourceMetadata") ? root.get("sourceMetadata") : root.path("sparxMetadata");
        validateSourceMetadata(sourceMetadata, artifactUid, notices);

        if (dashboardWrapper.isMissingNode() || dashboardWrapper.isNull() || !dashboardWrapper.path("dashboard").isObject()) {
            notices.add(error("metric_queries.validation.grafana.invalid_dashboard",
                    "grafanaDashboard.dashboard is missing or not an object", artifactUid, "/grafanaDashboard"));
            return ValidateResult.of(notices);
        }

        JsonNode dashboard = dashboardWrapper.path("dashboard");
        JsonNode panels = dashboard.path("panels");
        if (!panels.isArray()) {
            notices.add(warning("metric_queries.validation.grafana.no_panels",
                    "panels is missing or not an array", artifactUid, "/grafanaDashboard/dashboard/panels"));
            return ValidateResult.of(notices);
        }
        if (panels.isEmpty()) {
            notices.add(warning("metric_queries.validation.grafana.no_panels",
                    "panels is empty", artifactUid, "/grafanaDashboard/dashboard/panels"));
            return ValidateResult.of(notices);
        }
        if (panels.size() > 1) {
            notices.add(warning("metric_queries.validation.grafana.extra_panels_ignored",
                    "panels.length=" + panels.size() + " — only panels[0] is processed", artifactUid,
                    "/grafanaDashboard/dashboard/panels"));
        }

        validateFirstPanelTree(panels, artifactUid, notices);
        validateTargetsOutsideFirstPanel(panels, artifactUid, notices);

        long errorCount = notices.stream().filter(n -> "error".equals(n.level())).count();
        log.info("metric-queries validation for uid={}: {} notice(s), {} error(s)", artifactUid, notices.size(), errorCount);
        return notices.isEmpty() ? ValidateResult.empty() : ValidateResult.of(notices);
    }

    private void validateSourceMetadata(JsonNode metadata, String artifactUid, List<ArtifactNotice> notices) {
        if (metadata == null || metadata.isMissingNode() || metadata.isNull() || !metadata.isObject()) {
            notices.add(error("metric_queries.validation.metadata.invalid_schema",
                    "sourceMetadata is missing or not an object", artifactUid, "/sourceMetadata"));
            return;
        }

        String url = metadata.path("apiMetricTemplateUrl").asText(null);
        if (url == null || url.isBlank() || !ABSOLUTE_HTTP_URL.matcher(url).matches()) {
            notices.add(error("metric_queries.validation.metadata.invalid_url",
                    "sourceMetadata.apiMetricTemplateUrl is missing or not an absolute URL", artifactUid,
                    "/sourceMetadata/apiMetricTemplateUrl"));
        } else if (!GRAFANA_DASHBOARD_URL.matcher(url).find()) {
            notices.add(error("metric_queries.validation.metadata.not_grafana_url",
                    "sourceMetadata.apiMetricTemplateUrl is not a Grafana dashboard URL: " + url, artifactUid,
                    "/sourceMetadata/apiMetricTemplateUrl"));
        }

        String entityType = metadata.path("entity_type").asText(null);
        if (entityType == null || !ALLOWED_ENTITY_TYPES.contains(entityType)) {
            notices.add(error("metric_queries.validation.metadata.invalid_entity_type",
                    "sourceMetadata.entity_type is missing or unknown: " + entityType, artifactUid,
                    "/sourceMetadata/entity_type"));
        }

        String name = metadata.path("name").asText(null);
        if (name == null || name.isBlank()) {
            notices.add(warning("metric_queries.validation.metadata.empty_name",
                    "sourceMetadata.name is empty", artifactUid, "/sourceMetadata/name"));
        }
    }

    private void validateFirstPanelTree(JsonNode panels, String artifactUid, List<ArtifactNotice> notices) {
        boolean hasTargetMetric = false;

        for (PanelNode panelNode : GrafanaPanelTraversal.firstPanelTree(panels)) {
            JsonNode datasource = panelNode.panel().path("datasource");
            JsonNode effectiveDatasource = panelNode.effectiveDatasource();
            String datasourceType = effectiveDatasource == null
                    ? null
                    : normalizeDatasourceType(effectiveDatasource.path("type").asText(null));

            if (!datasource.isMissingNode() && !datasource.isNull()
                    && (datasource.path("type").isMissingNode() || !datasource.path("type").isTextual())) {
                notices.add(warning("metric_queries.validation.grafana.invalid_panel_datasource",
                        "panel datasource is present but has no textual 'type'", artifactUid,
                        panelNode.pointer() + "/datasource"));
            }
            if (!datasource.isMissingNode() && !datasource.isNull()
                    && datasource.path("type").isTextual()
                    && !KNOWN_DATASOURCE_TYPES.contains(datasource.path("type").asText())) {
                notices.add(warning("metric_queries.validation.grafana.unknown_datasource_type",
                        "datasource.type='" + datasource.path("type").asText() + "' is not a known type", artifactUid,
                        panelNode.pointer() + "/datasource"));
            }

            JsonNode targets = panelNode.panel().path("targets");
            if (!targets.isArray()) {
                continue;
            }
            for (int i = 0; i < targets.size(); i++) {
                JsonNode target = targets.get(i);
                String context = panelNode.pointer() + "/targets/" + i;
                String refId = target.path("refId").asText(null);

                if (refId == null || refId.isBlank()) {
                    notices.add(error("metric_queries.validation.grafana.empty_refId",
                            "target[" + i + "].refId is missing or empty", artifactUid, context));
                    continue;
                }
                if (TARGET_REF_IDS.contains(refId)) {
                    hasTargetMetric = true;
                }
                validateQueryExpression(target, datasourceType, refId, artifactUid, context, notices);
            }
        }

        if (!hasTargetMetric) {
            notices.add(warning("metric_queries.validation.grafana.no_target_metrics",
                    "no target with refId in {A75,A95,B,C,E4xx} found in panels[0] tree", artifactUid,
                    "/grafanaDashboard/dashboard/panels/0/targets"));
        }
    }

    private void validateQueryExpression(JsonNode target, String datasourceType, String refId,
                                          String artifactUid, String context, List<ArtifactNotice> notices) {
        if ("prometheus".equals(datasourceType)) {
            String expr = target.path("expr").asText(null);
            if (expr == null || expr.isBlank()) {
                notices.add(error("metric_queries.validation.grafana.empty_query",
                        "target refId=" + refId + ": expr is empty (prometheus)", artifactUid, context));
            }
        } else if ("opensearch".equals(datasourceType)) {
            String query = target.path("query").asText(null);
            if (query == null || query.isBlank()) {
                notices.add(error("metric_queries.validation.grafana.empty_query",
                        "target refId=" + refId + ": query is empty (opensearch)", artifactUid, context));
            }
        }
    }

    private void validateTargetsOutsideFirstPanel(JsonNode panels, String artifactUid, List<ArtifactNotice> notices) {
        for (int p = 1; p < panels.size(); p++) {
            String panelPointer = "/grafanaDashboard/dashboard/panels/" + p;
            for (PanelNode panelNode : GrafanaPanelTraversal.treeOf(panels.get(p), panelPointer, null)) {
                JsonNode targets = panelNode.panel().path("targets");
                if (!targets.isArray()) continue;
                for (int i = 0; i < targets.size(); i++) {
                    String refId = targets.get(i).path("refId").asText(null);
                    if (TARGET_REF_IDS.contains(refId)) {
                        notices.add(warning("metric_queries.validation.grafana.targets_outside_first_panel",
                                "target refId=" + refId + " found outside panels[0], ignored by Transformer",
                                artifactUid, panelNode.pointer() + "/targets/" + i));
                    }
                }
            }
        }
    }

    private String normalizeDatasourceType(String type) {
        if (type == null) return null;
        return "elasticsearch".equals(type) ? "opensearch" : type;
    }

    private ArtifactNotice error(String code, String message, String entityUid, String context) {
        return new ArtifactNotice(null, null, code, "error", "validation",
                null, null, entityUid, null, message, toDetailsJson(message), context, null, null, null);
    }

    private ArtifactNotice warning(String code, String message, String entityUid, String context) {
        return new ArtifactNotice(null, null, code, "warning", "validation",
                null, null, entityUid, null, message, toDetailsJson(message), context, null, null, null);
    }

    private String toDetailsJson(String message) {
        try {
            return objectMapper.writeValueAsString(java.util.Map.of("message", message));
        } catch (Exception e) {
            return "{}";
        }
    }
}
