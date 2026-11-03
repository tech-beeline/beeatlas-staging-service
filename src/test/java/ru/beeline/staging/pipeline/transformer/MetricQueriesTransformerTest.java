package ru.beeline.staging.pipeline.transformer;

import ru.beeline.staging.pipeline.StageContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.dto.notice.TransformResult;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

class MetricQueriesTransformerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final MetricQueriesTransformer transformer = new MetricQueriesTransformer(objectMapper);

    @Test
    void transformsPrometheusDashboard_parameterizesAndDedupsA75A95() throws Exception {
        String raw = """
            {
              "sparxMetadata": {"entity_type": "product", "name": "beeatlas", "apiMetricTemplateUrl": "https://grafana/d/56_72PcHk/x"},
              "resolvedDatasources": {"${DATASOURCE}": {"uid": "prom-uid-1", "name": "Prometheus-BeeInside", "type": "prometheus"}},
              "grafanaDashboard": {
                "dashboard": {
                  "panels": [
                    {
                      "datasource": {"type": "prometheus", "uid": "${DATASOURCE}"},
                      "targets": [
                        {"refId": "A75", "datasource": {"type": "prometheus", "uid": "${DATASOURCE}"},
                         "expr": "histogram_quantile(0.75, sum by(le)(increase(http_server_requests_seconds_bucket{ uri=~\\"(?i)$URI\\", method=\\"$METHOD\\"}[5m]))) * 1000"},
                        {"refId": "A95", "datasource": {"type": "prometheus", "uid": "${DATASOURCE}"},
                         "expr": "histogram_quantile(0.95, sum by(le)(increase(http_server_requests_seconds_bucket{ uri=~\\"(?i)$URI\\", method=\\"$METHOD\\"}[5m]))) * 1000"},
                        {"refId": "B", "datasource": {"type": "prometheus", "uid": "${DATASOURCE}"},
                         "expr": "sum (delta (http_server_requests_seconds_count{uri=~\\"(?i)$URI\\", method=\\"$METHOD\\"}[5m]))"},
                        {"refId": "C", "datasource": {"type": "prometheus", "uid": "${DATASOURCE}"},
                         "expr": "sum (delta (http_server_requests_seconds_count{uri=~\\"(?i)$URI\\", method=\\"$METHOD\\", status=~\\"5..\\"}[5m]))"},
                        {"refId": "E4xx", "datasource": {"type": "prometheus", "uid": "${DATASOURCE}"},
                         "expr": "sum (delta (http_server_requests_seconds_count{uri=~\\"(?i)$URI\\", method=\\"$METHOD\\", status=~\\"4..\\"}[5m]))"}
                      ]
                    }
                  ]
                }
              }
            }
            """;

        TransformResult result = transformer.transform("beeatlas", raw, StageContext.empty());
        MetricQueriesObjectPublish snapshot = (MetricQueriesObjectPublish) result.snapshot();

        assertThat(snapshot.entityType()).isEqualTo("product");
        assertThat(snapshot.uid()).isEqualTo("beeatlas");
        assertThat(snapshot.metricTemplates()).hasSize(4);
        assertThat(snapshot.metricTemplates()).extracting(MetricTemplate::metricCode)
                .containsExactlyInAnyOrder("total_rate", "error_rate", "latency_percentile", "client_error_rate");

        MetricTemplate latency = findByCode(snapshot, "latency_percentile");
        JsonNode latencyTemplate = latency.template();
        assertThat(latencyTemplate.path("refId").asText()).isEqualTo("A75");
        assertThat(latencyTemplate.path("percentile").asDouble()).isEqualTo(75.0);
        assertThat(latencyTemplate.path("datasource").path("type").asText()).isEqualTo("prometheus");
        assertThat(latencyTemplate.path("datasource").path("uid").asText()).isEqualTo("prom-uid-1");
        String latencyExpr = latencyTemplate.path("expr").asText();
        assertThat(latencyExpr)
                .contains("{{percentile}}")
                .contains("{{aggregation_period}}")
                .contains("{{uri}}")
                .contains("{{method}}")
                .doesNotContain("$URI").doesNotContain("$METHOD").doesNotContain("0.75").doesNotContain("[5m]");

        MetricTemplate totalRate = findByCode(snapshot, "total_rate");
        assertThat(totalRate.template().path("expr").asText())
                .isEqualTo("sum (delta (http_server_requests_seconds_count{uri=~\"(?i){{uri}}\", method=\"{{method}}\"}[{{aggregation_period}}]))");

        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains("metric_queries.transform.warning.duplicate_refId")
                .doesNotContain("metric_queries.transform.warning.latency_percentile_mismatch");
    }

    @Test
    void transformsOpenSearchDashboard_bucketAggsAndPercentilesMetrics() throws Exception {
        String raw = """
            {
              "sparxMetadata": {"entity_type": "object", "name": "grafana-source-1", "apiMetricTemplateUrl": "https://grafana/d/hwzG1EcNz/x"},
              "resolvedDatasources": {"${DATASOURCE}": {"uid": "os-uid-1", "name": "logstash-ingress", "type": "elasticsearch"}},
              "grafanaDashboard": {
                "dashboard": {
                  "panels": [
                    {
                      "datasource": {"type": "elasticsearch", "uid": "${DATASOURCE}"},
                      "targets": [
                        {"refId": "A75", "query": "json.request_uri.keyword: /${REGEX_URI:raw}/ AND json.request_method: \\"$METHOD\\"",
                         "bucketAggs": [{"type": "date_histogram", "settings": {"interval": "5m"}}],
                         "metrics": [{"type": "percentiles", "settings": {"percents": ["75"]}}]},
                        {"refId": "A95", "query": "json.request_uri.keyword: /${REGEX_URI:raw}/ AND json.request_method: \\"$METHOD\\"",
                         "bucketAggs": [{"type": "date_histogram", "settings": {"interval": "5m"}}],
                         "metrics": [{"type": "percentiles", "settings": {"percents": ["95"]}}]},
                        {"refId": "B", "query": "json.request_uri.keyword: /${REGEX_URI:raw}/ AND json.request_method: \\"$METHOD\\"",
                         "bucketAggs": [{"type": "date_histogram", "settings": {"interval": "5m"}}],
                         "metrics": [{"type": "count"}]},
                        {"refId": "C", "query": "json.request_uri.keyword: /${REGEX_URI:raw}/ AND json.status: [500 TO 599]",
                         "bucketAggs": [{"type": "date_histogram", "settings": {"interval": "5m"}}],
                         "metrics": [{"type": "count"}]},
                        {"refId": "E4xx", "query": "json.request_uri.keyword: /${REGEX_URI:raw}/ AND json.status: [400 TO 499]",
                         "bucketAggs": [{"type": "date_histogram", "settings": {"interval": "auto"}}],
                         "metrics": [{"type": "count"}]}
                      ]
                    }
                  ]
                }
              }
            }
            """;

        TransformResult result = transformer.transform("grafana-source-1", raw, StageContext.empty());
        MetricQueriesObjectPublish snapshot = (MetricQueriesObjectPublish) result.snapshot();

        assertThat(snapshot.metricTemplates()).hasSize(4);

        MetricTemplate latency = findByCode(snapshot, "latency_percentile");
        JsonNode latencyTemplate = latency.template();
        assertThat(latencyTemplate.path("datasource").path("type").asText()).isEqualTo("opensearch");
        assertThat(latencyTemplate.path("datasource").path("uid").asText()).isEqualTo("os-uid-1");
        assertThat(latencyTemplate.has("expr")).isFalse();
        assertThat(latencyTemplate.path("query").asText())
                .contains("{{uri_regex}}").contains("{{method}}")
                .doesNotContain("$METHOD").doesNotContain("REGEX_URI");
        assertThat(latencyTemplate.path("bucketAggs").get(0).path("settings").path("interval").asText())
                .isEqualTo("{{aggregation_period}}");
        assertThat(latencyTemplate.path("metrics").get(0).path("settings").path("percents").get(0).asText())
                .isEqualTo("{{percentile}}");
        assertThat(latencyTemplate.path("percentile").asDouble()).isEqualTo(75.0);

        MetricTemplate clientError = findByCode(snapshot, "client_error_rate");
        assertThat(clientError.template().path("bucketAggs").get(0).path("settings").path("interval").asText())
                .isEqualTo("auto");
    }

    @Test
    void doesNotParameterizeArtifactNameInOpenSearchQuery() throws Exception {
        String raw = """
            {
              "sourceMetadata": {"entity_type": "product", "name": "mapic"},
              "resolvedDatasources": {"${DATASOURCE}": {"uid": "os-uid-1", "type": "elasticsearch"}},
              "grafanaDashboard": {"dashboard": {"panels": [
                {
                  "datasource": {"type": "elasticsearch"},
                  "targets": [
                    {"refId": "B",
                     "query": "json.host.keyword: \\"gw-geo.mapic.vimpelcom.ru\\" AND json.request_path.keyword: /${REGEX_URI:raw}/ AND json.request_method: \\"$METHOD\\" AND json.consumer_cmdb: $CLIENT_CODE",
                     "bucketAggs": [{"type": "date_histogram", "settings": {"interval": "5m"}}],
                     "metrics": [{"type": "count"}]}
                  ]
                }
              ]}}
            }
            """;

        TransformResult result = transformer.transform("mapic", raw, StageContext.empty());
        MetricQueriesObjectPublish snapshot = (MetricQueriesObjectPublish) result.snapshot();

        String query = findByCode(snapshot, "total_rate").template().path("query").asText();
        assertThat(query)
                .contains("json.host.keyword: \"gw-geo.mapic.vimpelcom.ru\"")
                .doesNotContain("{{artifact_name}}")
                .contains("{{uri_regex}}")
                .contains("{{method}}")
                .contains("$CLIENT_CODE");
    }

    @Test
    void doesNotParameterizeArtifactNameInPrometheusExpr() throws Exception {
        String raw = """
            {
              "sourceMetadata": {"entity_type": "product", "name": "mapic"},
              "resolvedDatasources": {"${DATASOURCE}": {"uid": "prom-uid-1", "type": "prometheus"}},
              "grafanaDashboard": {"dashboard": {"panels": [
                {
                  "datasource": {"type": "prometheus"},
                  "targets": [
                    {"refId": "B", "expr": "sum(rate(http_server_requests_seconds_count{service=\\"mapic\\"}[5m]))"}
                  ]
                }
              ]}}
            }
            """;

        TransformResult result = transformer.transform("mapic", raw, StageContext.empty());
        MetricQueriesObjectPublish snapshot = (MetricQueriesObjectPublish) result.snapshot();

        String expr = findByCode(snapshot, "total_rate").template().path("expr").asText();
        assertThat(expr)
                .contains("service=\"mapic\"")
                .contains("{{aggregation_period}}")
                .doesNotContain("{{artifact_name}}")
                .doesNotContain("[5m]");
    }

    @Test
    void emptyPanels_producesEmptySnapshotWithWarnings() throws Exception {
        String raw = """
            {
              "sparxMetadata": {"entity_type": "container", "name": "x", "apiMetricTemplateUrl": "https://grafana/d/abc/x"},
              "resolvedDatasources": {},
              "grafanaDashboard": {"dashboard": {"panels": []}}
            }
            """;

        TransformResult result = transformer.transform("uid-1", raw, StageContext.empty());
        MetricQueriesObjectPublish snapshot = (MetricQueriesObjectPublish) result.snapshot();

        assertThat(snapshot.metricTemplates()).isEmpty();
        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains("metric_queries.transform.warning.empty_panels",
                        "metric_queries.transform.error.empty_metrics");
        assertThat(result.notices()).filteredOn(n -> "metric_queries.transform.error.empty_metrics".equals(n.code()))
                .allMatch(n -> "error".equals(n.level()));
    }

    @Test
    void transformsRealPrometheusSample() throws Exception {
        TransformResult result = transformSample("metric-queries/prometheus-dashboard.json",
                "product", "beeatlas", "prometheus", "prom-uid-1");

        MetricQueriesObjectPublish snapshot = (MetricQueriesObjectPublish) result.snapshot();
        assertThat(snapshot.metricTemplates()).hasSize(4);

        MetricTemplate latency = findByCode(snapshot, "latency_percentile");
        assertThat(latency.template().path("refId").asText()).isEqualTo("A75");
        assertThat(latency.template().path("percentile").asDouble()).isEqualTo(75.0);
        assertThat(latency.template().path("datasource").path("type").asText()).isEqualTo("prometheus");
        assertThat(latency.template().path("expr").asText())
                .contains("histogram_quantile({{percentile}}")
                .contains("[{{aggregation_period}}]")
                .contains("{{uri}}")
                .contains("{{method}}");

        assertThat(findByCode(snapshot, "total_rate").template().path("refId").asText()).isEqualTo("B");
        assertThat(findByCode(snapshot, "error_rate").template().path("refId").asText()).isEqualTo("C");
        assertThat(findByCode(snapshot, "client_error_rate").template().path("refId").asText()).isEqualTo("E4xx");

        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains("metric_queries.transform.warning.duplicate_refId");
    }

    @Test
    void transformsRealOpenSearchSample_ignoresTargetDatasourceAndExpr() throws Exception {
        TransformResult result = transformSample("metric-queries/opensearch-dashboard.json",
                "object", "grafana-source-1", "elasticsearch", "os-uid-1");

        MetricQueriesObjectPublish snapshot = (MetricQueriesObjectPublish) result.snapshot();
        assertThat(snapshot.metricTemplates()).hasSize(4);

        MetricTemplate latency = findByCode(snapshot, "latency_percentile");
        assertThat(latency.template().path("datasource").path("type").asText()).isEqualTo("opensearch");
        assertThat(latency.template().path("datasource").path("uid").asText()).isEqualTo("os-uid-1");
        assertThat(latency.template().has("expr")).isFalse();
        assertThat(latency.template().path("query").asText())
                .contains("{{uri_regex}}")
                .contains("{{method}}")
                .doesNotContain("${REGEX_URI:raw}")
                .doesNotContain("$METHOD");
        assertThat(latency.template().path("bucketAggs").get(0).path("settings").path("interval").asText())
                .isEqualTo("{{aggregation_period}}");
        assertThat(latency.template().path("metrics").get(0).path("settings").path("percents").get(0).asText())
                .isEqualTo("{{percentile}}");

        MetricTemplate clientError = findByCode(snapshot, "client_error_rate");
        assertThat(clientError.template().has("expr")).isFalse();
        assertThat(clientError.template().path("bucketAggs").get(0).path("settings").path("interval").asText())
                .isEqualTo("auto");
    }

    @Test
    void traversesNestedPanelsInCanonicalOrderAndInheritsDatasource() throws Exception {
        String raw = """
            {
              "sparxMetadata": {"entity_type": "container", "name": "nested"},
              "resolvedDatasources": {"${DATASOURCE}": {"uid": "prom-uid-1"}},
              "grafanaDashboard": {"dashboard": {"panels": [
                {
                  "datasource": {"type": "prometheus"},
                  "panels": [
                    {
                      "gridPos": {"x": 0, "y": 10},
                      "datasource": {"type": "opensearch"},
                      "targets": [
                        {"refId": "C", "query": "json.status:[500 TO 599]",
                         "bucketAggs": [{"type": "date_histogram", "settings": {"interval": "5m"}}],
                         "metrics": [{"type": "count"}]}
                      ]
                    },
                    {
                      "gridPos": {"x": 0, "y": 0},
                      "targets": [
                        {"refId": "B", "expr": "sum(rate(x[5m]))"}
                      ]
                    }
                  ]
                }
              ]}}
            }
            """;

        TransformResult result = transformer.transform("uid-nested", raw, StageContext.empty());
        MetricQueriesObjectPublish snapshot = (MetricQueriesObjectPublish) result.snapshot();

        assertThat(snapshot.metricTemplates()).extracting(MetricTemplate::metricCode)
                .containsExactly("total_rate", "error_rate");
        assertThat(snapshot.metricTemplates().get(0).template().path("datasource").path("type").asText())
                .isEqualTo("prometheus");
        assertThat(snapshot.metricTemplates().get(1).template().path("datasource").path("type").asText())
                .isEqualTo("opensearch");
    }

    @Test
    @DisplayName("Читает метаданные из sourceMetadata (fdm-products)")
    void readsSourceMetadataKey() throws Exception {
        String raw = """
                {"sourceMetadata":{"entity_type":"product","name":"beeatlas"},
                 "resolvedDatasources":{"${DATASOURCE}":{"uid":"prom","type":"prometheus"}},
                 "grafanaDashboard":{"dashboard":{"panels":[
                   {"datasource":{"type":"prometheus"},"targets":[
                     {"refId":"B","expr":"sum(rate(x[5m]))"}]}]}}}
                """;

        TransformResult result = transformer.transform("beeatlas", raw, StageContext.empty());
        MetricQueriesObjectPublish snapshot = (MetricQueriesObjectPublish) result.snapshot();

        assertThat(snapshot.entityType()).isEqualTo("product");
        assertThat(snapshot.metricTemplates()).hasSize(1);
    }

    private TransformResult transformSample(String resource, String entityType, String artifactName,
                                             String datasourceType, String datasourceUid) throws Exception {
        String dashboard;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as("resource " + resource).isNotNull();
            dashboard = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }

        var root = objectMapper.createObjectNode();
        var sparxMetadata = objectMapper.createObjectNode();
        sparxMetadata.put("entity_type", entityType);
        sparxMetadata.put("name", artifactName);
        root.set("sparxMetadata", sparxMetadata);

        var resolved = objectMapper.createObjectNode();
        var ds = objectMapper.createObjectNode();
        ds.put("uid", datasourceUid);
        ds.put("type", datasourceType);
        resolved.set("${DATASOURCE}", ds);
        root.set("resolvedDatasources", resolved);

        var wrapper = objectMapper.createObjectNode();
        wrapper.set("dashboard", objectMapper.readTree(dashboard));
        root.set("grafanaDashboard", wrapper);

        return transformer.transform(artifactName, objectMapper.writeValueAsString(root), StageContext.empty());
    }

    private MetricTemplate findByCode(MetricQueriesObjectPublish snapshot, String metricCode) {
        Predicate<MetricTemplate> matches = t -> metricCode.equals(t.metricCode());
        Optional<MetricTemplate> found = snapshot.metricTemplates().stream().filter(matches).findFirst();
        assertThat(found).as("metric_code=" + metricCode).isPresent();
        return found.get();
    }
}
