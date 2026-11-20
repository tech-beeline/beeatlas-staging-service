package ru.beeline.staging.pipeline.validator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.dto.notice.ValidateResult;
import ru.beeline.staging.pipeline.StageContext;

import static org.assertj.core.api.Assertions.assertThat;

class MetricQueriesValidatorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final MetricQueriesValidator validator = new MetricQueriesValidator(objectMapper);

    @Test
    @DisplayName("Валидный Prometheus-дашборд без notices")
    void acceptsValidPrometheusDashboard() throws Exception {
        ValidateResult result = validate("""
                {"grafanaDashboard":{"dashboard":{"panels":[
                  {"datasource":{"type":"prometheus"},"targets":[
                    {"refId":"B","expr":"sum(rate(x[5m]))"}]}]}}}
                """);

        assertThat(result.notices()).isEmpty();
    }

    @Test
    @DisplayName("Валидный OpenSearch-дашборд проверяет query, а не expr")
    void acceptsValidOpenSearchDashboard() throws Exception {
        ValidateResult result = validate("""
                {"grafanaDashboard":{"dashboard":{"panels":[
                  {"datasource":{"type":"elasticsearch"},"targets":[
                    {"refId":"B","query":"json.status:[500 TO 599]"}]}]}}}
                """);

        assertThat(result.notices()).isEmpty();
    }

    @Test
    @DisplayName("OpenSearch без query — error empty_query")
    void reportsEmptyQueryForOpenSearch() throws Exception {
        ValidateResult result = validate("""
                {"grafanaDashboard":{"dashboard":{"panels":[
                  {"datasource":{"type":"elasticsearch"},"targets":[
                    {"refId":"B"}]}]}}}
                """);

        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains("metric_queries.validation.grafana.empty_query");
    }

    @Test
    @DisplayName("Prometheus без expr — error empty_query")
    void reportsEmptyQueryForPrometheus() throws Exception {
        ValidateResult result = validate("""
                {"grafanaDashboard":{"dashboard":{"panels":[
                  {"datasource":{"type":"prometheus"},"targets":[
                    {"refId":"B"}]}]}}}
                """);

        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains("metric_queries.validation.grafana.empty_query");
    }

    @Test
    @DisplayName("Target без refId — error empty_refId")
    void reportsEmptyRefId() throws Exception {
        ValidateResult result = validate("""
                {"grafanaDashboard":{"dashboard":{"panels":[
                  {"datasource":{"type":"prometheus"},"targets":[
                    {"expr":"sum(rate(x[5m]))"}]}]}}}
                """);

        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains("metric_queries.validation.grafana.empty_refId");
    }

    @Test
    @DisplayName("Нет целевых refId — warning no_target_metrics")
    void reportsNoTargetMetrics() throws Exception {
        ValidateResult result = validate("""
                {"grafanaDashboard":{"dashboard":{"panels":[
                  {"datasource":{"type":"prometheus"},"targets":[
                    {"refId":"Z","expr":"sum(rate(x[5m]))"}]}]}}}
                """);

        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains("metric_queries.validation.grafana.no_target_metrics");
    }

    @Test
    @DisplayName("Дополнительные панели и целевой refId вне panels[0] дают warnings")
    void reportsExtraPanelsAndTargetsOutsideFirstPanel() throws Exception {
        ValidateResult result = validate("""
                {"grafanaDashboard":{"dashboard":{"panels":[
                  {"datasource":{"type":"prometheus"},"targets":[{"refId":"B","expr":"sum(x)"}]},
                  {"datasource":{"type":"prometheus"},"targets":[{"refId":"C","expr":"sum(y)"}]}]}}}
                """);

        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains("metric_queries.validation.grafana.extra_panels_ignored",
                        "metric_queries.validation.grafana.targets_outside_first_panel");
    }

    @Test
    @DisplayName("панель без datasource не приводит к NPE")
    void handlesPanelWithoutDatasource() throws Exception {
        ValidateResult result = validate("""
                {"grafanaDashboard":{"dashboard":{"panels":[
                  {"targets":[{"refId":"B","expr":"sum(rate(x[5m]))"}]}]}}}
                """);

        assertThat(result.notices()).isEmpty();
    }

    @Test
    @DisplayName("вложенные панели panels[0] валидируются, без ложного no_target_metrics")
    void validatesNestedPanelsOfFirstPanel() throws Exception {
        ValidateResult result = validate("""
                {"grafanaDashboard":{"dashboard":{"panels":[
                  {"datasource":{"type":"prometheus"},"panels":[
                    {"datasource":{"type":"opensearch"},"targets":[
                      {"refId":"B","query":"json.status:[500 TO 599]"}]}
                  ]}]}}}
                """);

        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .doesNotContain("metric_queries.validation.grafana.no_target_metrics");
    }

    @Test
    @DisplayName("������⢨� grafanaDashboard.dashboard - error invalid_dashboard")
    void reportsInvalidDashboard() throws Exception {
        ValidateResult result = validate("""
                {"grafanaDashboard":{}}
                """);

        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains("metric_queries.validation.grafana.invalid_dashboard");
    }

    @Test
    @DisplayName("Некорректный URL sourceMetric — error invalid_url")
    void reportsInvalidSourceMetricUrl() throws Exception {
        ValidateResult result = validate("""
                {"sourceMetadata":{"entity_type":"product","name":"beeatlas","apiMetricTemplateUrl":"not-a-url"},
                 "grafanaDashboard":{"dashboard":{"panels":[]}}}
                """);

        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains("metric_queries.validation.metadata.invalid_url");
    }

    @Test
    @DisplayName("URL не на дашборд Grafana — error not_grafana_url")
    void reportsNonGrafanaUrl() throws Exception {
        ValidateResult result = validate("""
                {"sourceMetadata":{"entity_type":"product","name":"beeatlas","apiMetricTemplateUrl":"https://grafana.example/foo"},
                 "grafanaDashboard":{"dashboard":{"panels":[]}}}
                """);

        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains("metric_queries.validation.metadata.not_grafana_url");
    }

    @Test
    @DisplayName("Пустое имя и недопустимый entity_type — warning/error")
    void reportsInvalidMetaFields() throws Exception {
        ValidateResult result = validate("""
                {"sourceMetadata":{"entity_type":"unknown","name":" ","apiMetricTemplateUrl":"https://grafana/d/abc/x"},
                 "grafanaDashboard":{"dashboard":{"panels":[]}}}
                """);

        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains("metric_queries.validation.metadata.invalid_entity_type",
                        "metric_queries.validation.metadata.empty_name");
    }

    @Test
    @DisplayName("discovered-interface — допустимый entity_type")
    void acceptsDiscoveredInterfaceEntityType() throws Exception {
        ValidateResult result = validate("""
                {"sourceMetadata":{"entity_type":"discovered-interface","name":"Call","apiMetricTemplateUrl":"https://grafana/d/abc/x"},
                 "grafanaDashboard":{"dashboard":{"panels":[]}}}
                """);

        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .doesNotContain("metric_queries.validation.metadata.invalid_entity_type");
    }

    private ValidateResult validate(String raw) throws Exception {
        JsonNode root = objectMapper.readTree(raw);
        if (root.isObject() && !root.has("sourceMetadata")) {
            ((ObjectNode) root).set("sourceMetadata", validMetadata());
        }
        return validator.validate("uid-1", objectMapper.writeValueAsString(root), StageContext.empty());
    }

    private JsonNode validMetadata() {
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.put("entity_type", "product");
        metadata.put("name", "beeatlas");
        metadata.put("apiMetricTemplateUrl", "https://grafana/d/abc/x");
        return metadata;
    }
}
