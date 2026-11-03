package ru.beeline.staging.grafana;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Canonical traversal of the {@code panels[0]} tree of a Grafana dashboard.
 *
 * <p>Child panels are visited in {@code gridPos} order (y, then x); ties and panels without
 * {@code gridPos} keep their original array order. Nested panels are traversed recursively with
 * the same rule. Every node keeps the JSON pointer of its original location so notices can point
 * to the exact panel.
 */
public final class GrafanaPanelTraversal {

    private static final String PANELS_POINTER = "/grafanaDashboard/dashboard/panels";

    private GrafanaPanelTraversal() {
    }

    /**
     * Returns the first top-level panel and all of its descendants in canonical order.
     */
    public static List<PanelNode> firstPanelTree(JsonNode panels) {
        if (!panels.isArray() || panels.isEmpty()) {
            return List.of();
        }
        return treeOf(panels.get(0), PANELS_POINTER + "/0", null);
    }

    /**
     * Returns {@code panel} and all of its descendants in canonical order.
     */
    public static List<PanelNode> treeOf(JsonNode panel, String pointer, JsonNode inheritedDatasource) {
        if (panel == null || !panel.isObject()) {
            return List.of();
        }
        List<PanelNode> result = new ArrayList<>();
        collect(panel, pointer, inheritedDatasource, result);
        return result;
    }

    private static void collect(JsonNode panel, String pointer, JsonNode inheritedDatasource,
                                List<PanelNode> result) {
        JsonNode ownDatasource = panel.path("datasource");
        JsonNode effectiveDatasource = hasDatasourceType(ownDatasource)
                ? ownDatasource
                : inheritedDatasource;
        result.add(new PanelNode(panel, pointer, effectiveDatasource));

        JsonNode children = panel.path("panels");
        if (!children.isArray() || children.isEmpty()) {
            return;
        }

        List<ChildPanel> sorted = new ArrayList<>(children.size());
        for (int i = 0; i < children.size(); i++) {
            sorted.add(new ChildPanel(children.get(i), i));
        }
        sorted.sort(Comparator
                .comparingInt((ChildPanel child) -> gridPos(child.panel(), "y"))
                .thenComparingInt(child -> gridPos(child.panel(), "x"))
                .thenComparingInt(ChildPanel::originalIndex));

        for (ChildPanel child : sorted) {
            collect(child.panel(), pointer + "/panels/" + child.originalIndex(),
                    effectiveDatasource, result);
        }
    }

    private static int gridPos(JsonNode panel, String axis) {
        return panel.path("gridPos").path(axis).asInt(Integer.MAX_VALUE);
    }

    private static boolean hasDatasourceType(JsonNode datasource) {
        return datasource.isObject()
                && datasource.path("type").isTextual()
                && !datasource.path("type").asText().isBlank();
    }

    private record ChildPanel(JsonNode panel, int originalIndex) {
    }

    /**
     * A panel together with its JSON pointer and the datasource inherited from its nearest parent.
     */
    public record PanelNode(JsonNode panel, String pointer, JsonNode inheritedDatasource) {

        /**
         * The datasource that applies to this panel: its own datasource when it declares a type,
         * otherwise the inherited one (may be {@code null}).
         */
        public JsonNode effectiveDatasource() {
            JsonNode ownDatasource = panel.path("datasource");
            return hasDatasourceType(ownDatasource) ? ownDatasource : inheritedDatasource;
        }
    }
}
