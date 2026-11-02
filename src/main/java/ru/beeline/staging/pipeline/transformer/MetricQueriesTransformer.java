package ru.beeline.staging.pipeline.transformer;

import ru.beeline.staging.pipeline.StageContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.dto.notice.TransformResult;
import ru.beeline.staging.grafana.GrafanaPanelTraversal;
import ru.beeline.staging.grafana.GrafanaPanelTraversal.PanelNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Component
@RequiredArgsConstructor
public class MetricQueriesTransformer implements ArtifactTransformer {

    public static final String MODULE_CODE = "metric-queries-transformer";

    private static final Set<String> KNOWN_DATASOURCE_TYPES = Set.of("prometheus", "opensearch", "grafana");

    private static final Map<String, String> REFID_TO_METRIC_CODE = Map.of(
            "B", "total_rate",
            "C", "error_rate",
            "A75", "latency_percentile",
            "A95", "latency_percentile",
            "E4xx", "client_error_rate");

    private static final Pattern MODIFIER_VAR = Pattern.compile("\\$\\{([A-Z_][A-Z0-9_]*):([^}]+)\\}");
    private static final Pattern BRACED_VAR   = Pattern.compile("\\$\\{([A-Z_][A-Z0-9_]*)\\}");
    private static final Pattern BARE_VAR     = Pattern.compile("(?<![/$])\\$([A-Z_][A-Z0-9_]*)");

    private static final Pattern RANGE_VECTOR = Pattern.compile("\\[(\\d+[smhdwy])]");

    private static final Pattern PERCENTILE_FUNC =
            Pattern.compile("(histogram_quantile|quantile_over_time)\\(\\s*(0?\\.\\d+|\\d+(?:\\.\\d+)?)\\s*,");

    private final ObjectMapper objectMapper;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() { return "Extracts targets from the panels[0] tree into a parameterized MetricQueriesObjectPublish snapshot"; }

    @Override
    public TransformResult transform(String artifactUid, String rawContent, StageContext context) throws Exception {
        JsonNode root = objectMapper.readTree(rawContent);
        JsonNode sourceMetadata = root.has("sourceMetadata") ? root.get("sourceMetadata") : root.path("sparxMetadata");
        JsonNode dashboard = root.path("grafanaDashboard").path("dashboard");
        JsonNode resolvedDatasources = root.path("resolvedDatasources");

        String entityType = sourceMetadata.path("entity_type").asText(null);

        List<ArtifactNotice> notices = new ArrayList<>();
        List<MetricTemplate> metricTemplates = new ArrayList<>();

        JsonNode panels = dashboard.path("panels");
        if (!panels.isArray() || panels.isEmpty()) {
            notices.add(warning("metric_queries.transform.warning.empty_panels", "panels is missing or empty",
                    artifactUid, "/grafanaDashboard/dashboard/panels"));
        } else {
            metricTemplates.addAll(extractFirstPanelTree(panels, resolvedDatasources, artifactUid, notices));
        }

        if (metricTemplates.isEmpty()) {
            notices.add(error("metric_queries.transform.error.empty_metrics",
                    "metricTemplates is empty after transformation", artifactUid,
                    "/grafanaDashboard/dashboard/panels/0/targets"));
        }

        MetricQueriesObjectPublish snapshot = new MetricQueriesObjectPublish(
                "1.0", Instant.now().toString(), entityType, artifactUid, metricTemplates);

        log.info("metric-queries transform for uid={}: {} metric template(s), {} notice(s)",
                artifactUid, metricTemplates.size(), notices.size());
        return TransformResult.of(snapshot, notices);
    }

    private List<MetricTemplate> extractFirstPanelTree(JsonNode panels, JsonNode resolvedDatasources,
                                                       String artifactUid,
                                                       List<ArtifactNotice> notices) {
        Map<String, MetricTemplate> byKey = new LinkedHashMap<>();
        Map<String, String> keptComparableTextByKey = new HashMap<>();

        for (PanelNode panelNode : GrafanaPanelTraversal.firstPanelTree(panels)) {
            String panelDatasourceType = resolvePanelDatasourceType(panelNode, artifactUid, notices);
            JsonNode targets = panelNode.panel().path("targets");
            if (!targets.isArray()) {
                continue;
            }

            for (int i = 0; i < targets.size(); i++) {
                JsonNode target = targets.get(i);
                String context = targetContext(panelNode.pointer(), i);
                String refId = target.path("refId").asText(null);
                String metricCode = REFID_TO_METRIC_CODE.get(refId);
                if (metricCode == null) {
                    notices.add(warning("metric_queries.transform.warning.unknown_refId", "refId=" + refId,
                            artifactUid, context));
                    continue;
                }

                String effectiveType = resolveTargetDatasourceType(target, panelDatasourceType, refId, context,
                        artifactUid, notices);
                ObjectNode node = (ObjectNode) target.deepCopy();
                applyJunkFieldRemoval(node, effectiveType);

                String datasourceUid = resolveDatasourceUid(resolvedDatasources, refId, context, artifactUid, notices);
                ObjectNode datasourceNode = objectMapper.createObjectNode();
                if (effectiveType != null) datasourceNode.put("type", effectiveType);
                datasourceNode.put("uid", datasourceUid);
                node.set("datasource", datasourceNode);

                Double percentile;
                String comparableText;
                if ("prometheus".equals(effectiveType)) {
                    percentile = applyPrometheusRules(node, datasourceUid, refId, context, artifactUid, notices);
                    comparableText = node.path("expr").asText(null);
                } else if ("opensearch".equals(effectiveType)) {
                    percentile = applyOpenSearchRules(node, datasourceUid, refId, context, artifactUid, notices);
                    comparableText = node.path("query").asText(null);
                } else {
                    percentile = null;
                    comparableText = null;
                }
                if (percentile != null) {
                    node.put("percentile", percentile);
                }

                String key = metricCode + "|" + effectiveType;
                if (byKey.containsKey(key)) {
                    notices.add(warning("metric_queries.transform.warning.duplicate_refId",
                            "refId=" + refId + " duplicates existing (metric_code=" + metricCode + ", datasource.type=" + effectiveType + ")",
                            artifactUid, context));
                    if ("latency_percentile".equals(metricCode)) {
                        String keptText = keptComparableTextByKey.get(key);
                        if (keptText != null && !keptText.equals(comparableText)) {
                            notices.add(warning("metric_queries.transform.warning.latency_percentile_mismatch",
                                    "refId=" + refId + " differs from the kept candidate beyond the percentile number",
                                    artifactUid, context));
                        }
                    }
                    continue;
                }
                byKey.put(key, new MetricTemplate(metricCode, node));
                keptComparableTextByKey.put(key, comparableText);
            }
        }

        return new ArrayList<>(byKey.values());
    }

    private String resolvePanelDatasourceType(PanelNode panelNode, String artifactUid,
                                               List<ArtifactNotice> notices) {
        JsonNode ownDatasource = panelNode.panel().path("datasource");
        JsonNode effectiveDatasource = panelNode.effectiveDatasource();
        boolean ownHasType = hasTextualType(ownDatasource);
        JsonNode source = ownHasType ? ownDatasource : effectiveDatasource;
        if (!hasTextualType(source)) {
            return null;
        }

        String rawType = source.path("type").asText();
        String normalized = normalizeDatasourceType(rawType);
        if (!KNOWN_DATASOURCE_TYPES.contains(normalized)) {
            if (ownHasType) {
                notices.add(warning("metric_queries.transform.warning.unknown_datasource_type",
                        "datasource.type=" + rawType, artifactUid, panelNode.pointer() + "/datasource"));
            }
            return null;
        }
        return "grafana".equals(normalized) ? null : normalized;
    }

    private String resolveTargetDatasourceType(JsonNode target, String panelType, String refId, String context,
                                                String artifactUid, List<ArtifactNotice> notices) {
        boolean hasExpr = target.path("expr").isTextual() && !target.path("expr").asText().isBlank();
        boolean hasOpenSearchShape = (target.path("bucketAggs").isArray() && !target.path("bucketAggs").isEmpty())
                || (target.path("query").isTextual() && !target.path("query").asText().isBlank());

        String structural = null;
        if (hasExpr && !hasOpenSearchShape) structural = "prometheus";
        else if (hasOpenSearchShape && !hasExpr) structural = "opensearch";

        if (structural != null && panelType != null && !structural.equals(panelType)) {
            notices.add(warning("metric_queries.transform.warning.datasource_type_conflict",
                    "refId=" + refId + ": target structure implies " + structural + " but panel datasource.type=" + panelType,
                    artifactUid, context));
            return structural;
        }
        if (structural != null) return structural;
        if (panelType != null) return panelType;

        notices.add(warning("metric_queries.transform.warning.unknown_datasource_type",
                "refId=" + refId + ": cannot determine datasource type", artifactUid, context));
        return null;
    }

    private void applyJunkFieldRemoval(ObjectNode node, String effectiveType) {
        if ("prometheus".equals(effectiveType)) {
            node.remove(List.of("query", "bucketAggs", "metrics", "timeField"));
        } else if ("opensearch".equals(effectiveType)) {
            node.remove(List.of("expr", "legendFormat"));
        }
    }

    private String resolveDatasourceUid(JsonNode resolvedDatasources, String refId, String context, String artifactUid,
                                         List<ArtifactNotice> notices) {
        String uid = resolvedDatasources.path("${DATASOURCE}").path("uid").asText(null);
        if (uid == null) {
            notices.add(warning("metric_queries.transform.warning.datasource_not_resolved",
                    "refId=" + refId + ": resolvedDatasources[\"${DATASOURCE}\"].uid missing, keeping literal ${DATASOURCE}",
                    artifactUid, context));
            return "${DATASOURCE}";
        }
        return uid;
    }

    private Double applyPrometheusRules(ObjectNode node, String datasourceUid, String refId,
                                         String context, String artifactUid, List<ArtifactNotice> notices) {
        if (!node.has("expr") || !node.get("expr").isTextual()) {
            return null;
        }
        String expr = parameterizeVariables(node.get("expr").asText(), datasourceUid);

        Matcher rangeMatcher = RANGE_VECTOR.matcher(expr);
        if (rangeMatcher.find()) {
            expr = rangeMatcher.replaceAll("[{{aggregation_period}}]");
        } else {
            notices.add(warning("metric_queries.transform.warning.missing_aggregation_period",
                    "refId=" + refId + ": no [N<unit>] range vector found", artifactUid, context));
        }

        Double percentile = null;
        Matcher percMatcher = PERCENTILE_FUNC.matcher(expr);
        if (percMatcher.find()) {
            percentile = toPercent(percMatcher.group(2));
            expr = expr.substring(0, percMatcher.start(2)) + "{{percentile}}" + expr.substring(percMatcher.end(2));
        }

        node.put("expr", expr);
        return percentile;
    }

    private Double applyOpenSearchRules(ObjectNode node, String datasourceUid, String refId,
                                         String context, String artifactUid, List<ArtifactNotice> notices) {
        if (node.has("query") && node.get("query").isTextual()) {
            node.put("query", parameterizeVariables(node.get("query").asText(), datasourceUid));
        }

        boolean foundDateHistogram = false;
        if (node.has("bucketAggs") && node.get("bucketAggs").isArray()) {
            for (JsonNode agg : node.get("bucketAggs")) {
                if (!"date_histogram".equals(agg.path("type").asText(null))) continue;
                foundDateHistogram = true;
                JsonNode settings = agg.path("settings");
                if (settings.isObject() && settings.has("interval")) {
                    String interval = settings.get("interval").asText();
                    if (!"auto".equals(interval)) {
                        ((ObjectNode) settings).put("interval", "{{aggregation_period}}");
                    }
                }
                break;
            }
        }
        if (!foundDateHistogram) {
            notices.add(warning("metric_queries.transform.warning.missing_aggregation_period",
                    "refId=" + refId + ": no date_histogram bucketAgg found", artifactUid, context));
        }

        Double percentile = null;
        if (node.has("metrics") && node.get("metrics").isArray()) {
            for (JsonNode metric : node.get("metrics")) {
                if (!"percentiles".equals(metric.path("type").asText(null))) continue;
                JsonNode settings = metric.path("settings");
                if (settings.isObject() && settings.has("percents")
                        && settings.get("percents").isArray() && !settings.get("percents").isEmpty()) {
                    percentile = toPercent(settings.get("percents").get(0).asText());
                    ArrayNode newPercents = objectMapper.createArrayNode();
                    newPercents.add("{{percentile}}");
                    ((ObjectNode) settings).set("percents", newPercents);
                }
                break;
            }
        }
        return percentile;
    }

    private String parameterizeVariables(String text, String datasourceUid) {
        if (text == null) return null;
        String result = replaceMatches(text, MODIFIER_VAR, datasourceUid);
        result = replaceMatches(result, BRACED_VAR, datasourceUid);
        result = replaceMatches(result, BARE_VAR, datasourceUid);
        return result;
    }

    private String replaceMatches(String text, Pattern pattern, String datasourceUid) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String replacement = mapVariableName(matcher.group(1), datasourceUid, matcher.group(0));
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private String mapVariableName(String name, String datasourceUid, String originalMatch) {
        return switch (name) {
            case "METHOD" -> "{{method}}";
            case "URI" -> "{{uri}}";
            case "REGEX_URI" -> "{{uri_regex}}";
            case "DATASOURCE" -> datasourceUid;
            default -> originalMatch;
        };
    }

    private double toPercent(String raw) {
        double value = Double.parseDouble(raw);
        return value <= 1.0 ? Math.round(value * 100.0) : value;
    }

    private String normalizeDatasourceType(String type) {
        return "elasticsearch".equals(type) ? "opensearch" : type;
    }

    private boolean hasTextualType(JsonNode datasource) {
        return datasource != null
                && datasource.isObject()
                && datasource.path("type").isTextual()
                && !datasource.path("type").asText().isBlank();
    }

    private String targetContext(String panelPointer, int index) {
        return panelPointer + "/targets/" + index;
    }

    private ArtifactNotice warning(String code, String message, String entityUid, String context) {
        return new ArtifactNotice(null, null, code, "warning", "transform",
                null, null, entityUid, null, message, toDetailsJson(message), context, null, null, null);
    }

    private ArtifactNotice error(String code, String message, String entityUid, String context) {
        return new ArtifactNotice(null, null, code, "error", "transform",
                null, null, entityUid, null, message, toDetailsJson(message), context, null, null, null);
    }

    private String toDetailsJson(String message) {
        try {
            return objectMapper.writeValueAsString(Map.of("message", message));
        } catch (Exception e) {
            return "{}";
        }
    }
}
