package ru.beeline.staging.pipeline.adapter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.grafana.GrafanaClient;
import ru.beeline.staging.grafana.dto.GrafanaDatasource;
import ru.beeline.staging.pipeline.StageContext;
import ru.beeline.staging.repository.RawDataRefRepository;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MetricQueriesAdapterTest {

    private final GrafanaClient grafanaClient = mock(GrafanaClient.class);
    private final RawDataRefRepository rawDataRefRepository = mock(RawDataRefRepository.class);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("Метаданные из payload: Grafana-дашборд загружается, datasource резолвится")
    void usesPayloadMetadataAndResolvesDatasource() throws Exception {
        MetricQueriesAdapter adapter = newAdapter();
        stubRawUpsert(11L);
        when(grafanaClient.getDashboardByUID("abc")).thenReturn(dashboardWithDatasource());
        when(grafanaClient.getDatasources()).thenReturn(List.of(
                new GrafanaDatasource("prom-uid-1", "Prometheus-BeeInside", "prometheus")));

        Map<String, Object> result = adapter.load("beeatlas", "1",
                contextWithPayload("""
                        {"apiMetricTemplateUrl":"https://grafana/d/abc/x","entity_type":"product","name":"beeatlas"}
                        """));

        assertThat(result).containsEntry("rawDataRefId", 11L);
        verify(grafanaClient).getDatasources();
    }

    @Test
    @DisplayName("Без payload адаптер падает: метаданные обязательны")
    void failsWhenPayloadMissing() {
        MetricQueriesAdapter adapter = newAdapter();

        assertThatThrownBy(() -> adapter.load("beeatlas", "1", StageContext.empty()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("apiMetricTemplateUrl");
    }

    @Test
    @DisplayName("Переменная DATASOURCE отсутствует — variable_not_found")
    void failsWhenDatasourceVariableMissing() throws Exception {
        MetricQueriesAdapter adapter = newAdapter();
        when(grafanaClient.getDashboardByUID("abc")).thenReturn(
                objectMapper.writeValueAsString(objectMapper.readTree("{\"dashboard\":{\"panels\":[]}}")));

        assertThatThrownBy(() -> adapter.load("beeatlas", "1", payloadContext()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("variable_not_found");
    }

    @Test
    @DisplayName("Datasource по имени не найден — not_found_in_list")
    void failsWhenDatasourceNameNotInList() throws Exception {
        MetricQueriesAdapter adapter = newAdapter();
        when(grafanaClient.getDashboardByUID("abc")).thenReturn(dashboardWithDatasource());
        when(grafanaClient.getDatasources()).thenReturn(List.of(
                new GrafanaDatasource("other-uid", "Other", "prometheus")));

        assertThatThrownBy(() -> adapter.load("beeatlas", "1", payloadContext()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not_found_in_list");
    }

    @Test
    @DisplayName("Ошибка получения списка datasources — resolving_failed")
    void failsWhenDatasourceListUnavailable() throws Exception {
        MetricQueriesAdapter adapter = newAdapter();
        when(grafanaClient.getDashboardByUID("abc")).thenReturn(dashboardWithDatasource());
        when(grafanaClient.getDatasources()).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> adapter.load("beeatlas", "1", payloadContext()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("resolving_failed");
    }

    @Test
    @DisplayName("Ручной запуск: дашборд запрашивается заново, кэш datasources сохраняется")
    void refreshesDashboardForManualRun() throws Exception {
        MetricQueriesAdapter adapter = newAdapter();
        stubRawUpsert(11L);
        when(grafanaClient.getDashboardByUID("abc")).thenReturn(dashboardWithDatasource());
        when(grafanaClient.getDatasources()).thenReturn(List.of(
                new GrafanaDatasource("prom-uid-1", "Prometheus-BeeInside", "prometheus")));

        adapter.load("beeatlas", "1", payloadContext("beeatlas-ui"));
        adapter.load("beeatlas", "1", payloadContext("beeatlas-ui"));

        verify(grafanaClient, times(2)).getDashboardByUID("abc");
        verify(grafanaClient, times(1)).getDatasources();
    }

    @Test
    @DisplayName("Плановый запуск: дашборд берётся из кэша процесса")
    void cachesDashboardForScheduledRun() throws Exception {
        MetricQueriesAdapter adapter = newAdapter();
        stubRawUpsert(11L);
        when(grafanaClient.getDashboardByUID("abc")).thenReturn(dashboardWithDatasource());
        when(grafanaClient.getDatasources()).thenReturn(List.of(
                new GrafanaDatasource("prom-uid-1", "Prometheus-BeeInside", "prometheus")));

        adapter.load("beeatlas", "1", payloadContext());
        adapter.load("beeatlas", "1", payloadContext());

        verify(grafanaClient, times(1)).getDashboardByUID("abc");
    }

    private MetricQueriesAdapter newAdapter() {
        return new MetricQueriesAdapter(grafanaClient, rawDataRefRepository, objectMapper);
    }

    private void stubRawUpsert(long id) {
        RawDataRefRepository.UpsertResult upsert = mock(RawDataRefRepository.UpsertResult.class);
        when(upsert.getId()).thenReturn(id);
        when(upsert.getInserted()).thenReturn(true);
        when(rawDataRefRepository.upsertByContentHash(anyString(), anyString(), anyString(), anyString(),
                any(byte[].class), anyString(), anyLong())).thenReturn(upsert);
    }

    private StageContext payloadContext() throws Exception {
        return payloadContext("fdm-products");
    }

    private StageContext payloadContext(String sourceCode) throws Exception {
        JsonNode payload = objectMapper.readTree("""
                {"apiMetricTemplateUrl":"https://grafana/d/abc/x","entity_type":"product","name":"beeatlas"}
                """);
        return new StageContext(1L, "metric-queries", sourceCode, "main", payload);
    }

    private StageContext contextWithPayload(String json) throws Exception {
        JsonNode payload = objectMapper.readTree(json);
        return new StageContext(1L, "metric-queries", "fdm-products", "main", payload);
    }

    private String dashboardWithDatasource() throws Exception {
        return objectMapper.writeValueAsString(objectMapper.readTree("""
                {"dashboard":{"templating":{"list":[
                    {"name":"DATASOURCE","current":{"value":"Prometheus-BeeInside"}}
                ]},"panels":[]}}
                """));
    }
}
