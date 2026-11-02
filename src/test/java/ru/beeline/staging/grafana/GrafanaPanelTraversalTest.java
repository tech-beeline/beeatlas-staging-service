package ru.beeline.staging.grafana;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.grafana.GrafanaPanelTraversal.PanelNode;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GrafanaPanelTraversalTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void traversesNestedPanelsByGridPosAndKeepsOriginalPointers() throws Exception {
        JsonNode panels = objectMapper.readTree("""
                [
                  {
                    "datasource": {"type": "prometheus"},
                    "panels": [
                      {"gridPos": {"x": 0, "y": 20}, "datasource": {"type": "opensearch"}},
                      {"gridPos": {"x": 10, "y": 0}, "datasource": {"type": "prometheus"}},
                      {"gridPos": {"x": 0, "y": 0}}
                    ]
                  }
                ]
                """);

        List<PanelNode> tree = GrafanaPanelTraversal.firstPanelTree(panels);

        assertThat(tree).hasSize(4);
        assertThat(tree).extracting(PanelNode::pointer).containsExactly(
                "/grafanaDashboard/dashboard/panels/0",
                "/grafanaDashboard/dashboard/panels/0/panels/2",
                "/grafanaDashboard/dashboard/panels/0/panels/1",
                "/grafanaDashboard/dashboard/panels/0/panels/0");
    }

    @Test
    void inheritsNearestDatasourceAndAllowsChildOverride() throws Exception {
        JsonNode panels = objectMapper.readTree("""
                [
                  {
                    "datasource": {"type": "prometheus"},
                    "panels": [
                      {"datasource": {"type": "opensearch"}},
                      {}
                    ]
                  }
                ]
                """);

        List<PanelNode> tree = GrafanaPanelTraversal.firstPanelTree(panels);

        assertThat(tree.get(0).effectiveDatasource().path("type").asText()).isEqualTo("prometheus");
        assertThat(tree.get(1).effectiveDatasource().path("type").asText()).isEqualTo("opensearch");
        assertThat(tree.get(2).effectiveDatasource().path("type").asText()).isEqualTo("prometheus");
    }

    @Test
    void returnsEmptyListWhenPanelsAreMissing() throws Exception {
        assertThat(GrafanaPanelTraversal.firstPanelTree(objectMapper.readTree("{}"))).isEmpty();
        assertThat(GrafanaPanelTraversal.firstPanelTree(objectMapper.readTree("[]"))).isEmpty();
    }
}
