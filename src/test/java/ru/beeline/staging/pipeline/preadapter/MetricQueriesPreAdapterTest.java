package ru.beeline.staging.pipeline.preadapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.client.SourceMetricClient;
import ru.beeline.staging.domain.Configuration;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.product.dto.ContainerMetricDto;
import ru.beeline.staging.product.dto.DiscoveredInterfaceMetricDto;
import ru.beeline.staging.product.dto.InterfaceMetricDto;
import ru.beeline.staging.product.dto.ProductMetricDto;
import ru.beeline.staging.product.dto.SourceMetricDto;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MetricQueriesPreAdapterTest {

    private final SourceMetricClient sourceMetricClient = mock(SourceMetricClient.class);
    private final MetricQueriesPreAdapter preAdapter =
            new MetricQueriesPreAdapter(sourceMetricClient, new ObjectMapper());

    @Test
    @DisplayName("Скан маппит products/containers/interfaces в FoundArtifact")
    void mapsSourceMetricEntitiesToFoundArtifacts() {
        when(sourceMetricClient.fetchAll()).thenReturn(sourceMetric(
                List.of(product("beeatlas", "https://grafana/d/abc/x")),
                List.of(container("billing", "https://grafana/d/def/y")),
                List.of(anInterface("pay-api", "https://grafana/d/ghi/z"))));

        List<ArtifactPreAdapter.FoundArtifact> found = preAdapter.scan(config());

        assertThat(found).extracting(ArtifactPreAdapter.FoundArtifact::uid)
                .containsExactly("beeatlas", "billing", "pay-api");
        assertThat(found.get(0).metadata())
                .containsEntry("entity_type", "product")
                .containsEntry("name", "beeatlas")
                .containsEntry("apiMetricTemplateUrl", "https://grafana/d/abc/x");
        assertThat(found.get(1).metadata()).containsEntry("entity_type", "container");
        assertThat(found.get(2).metadata()).containsEntry("entity_type", "interface");
        assertThat(preAdapter.scanWithNotices(config()).notices()).isEmpty();
    }

    @Test
    @DisplayName("Discovered-интерфейс становится артефактом discovered-interface")
    void mapsDiscoveredInterface() {
        DiscoveredInterfaceMetricDto discovered = new DiscoveredInterfaceMetricDto();
        discovered.setExternalId(" ext.api ");
        discovered.setName(" ");
        discovered.setSourceMetric("https://grafana/d/abc/x");
        SourceMetricDto dto = sourceMetric(List.of(), List.of(), List.of());
        dto.setDiscoveredInterfaces(List.of(discovered));
        when(sourceMetricClient.fetchAll()).thenReturn(dto);

        List<ArtifactPreAdapter.FoundArtifact> found = preAdapter.scan(config());

        assertThat(found).hasSize(1);
        assertThat(found.get(0).uid()).isEqualTo("ext.api");
        assertThat(found.get(0).metadata())
                .containsEntry("entity_type", "discovered-interface")
                .containsEntry("name", "ext.api")
                .containsEntry("apiMetricTemplateUrl", "https://grafana/d/abc/x");
    }

    @Test
    @DisplayName("Совпадение uid с interface отбрасывает discovered-interface")
    void dropsDiscoveredInterfaceOnDuplicateUid() {
        DiscoveredInterfaceMetricDto discovered = new DiscoveredInterfaceMetricDto();
        discovered.setExternalId("pay-api");
        discovered.setName("Pay");
        discovered.setSourceMetric("https://grafana/d/zzz/d");
        SourceMetricDto dto = sourceMetric(
                List.of(),
                List.of(),
                List.of(anInterface("pay-api", "https://grafana/d/ghi/z")));
        dto.setDiscoveredInterfaces(List.of(discovered));
        when(sourceMetricClient.fetchAll()).thenReturn(dto);

        ArtifactPreAdapter.ScanResult result = preAdapter.scanWithNotices(config());

        assertThat(result.found()).hasSize(1);
        assertThat(result.found().get(0).metadata()).containsEntry("entity_type", "interface");
        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .containsExactly("metric_queries.preadapter.scan.duplicate_uid");
    }

    @Test
    @DisplayName("Коллизия uid между уровнями: приоритет product, warning duplicate_uid")
    void keepsHigherLevelOnDuplicateUid() {
        when(sourceMetricClient.fetchAll()).thenReturn(sourceMetric(
                List.of(product("shared", "https://grafana/d/a/x")),
                List.of(container("shared", "https://grafana/d/b/y")),
                List.of()));

        ArtifactPreAdapter.ScanResult result = preAdapter.scanWithNotices(config());

        assertThat(result.found()).hasSize(1);
        assertThat(result.found().get(0).metadata()).containsEntry("entity_type", "product");
        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .containsExactly("metric_queries.preadapter.scan.duplicate_uid");
        assertThat(result.notices().get(0).level()).isEqualTo("warning");
        assertThat(result.notices().get(0).entityUid()).isEqualTo("shared");
    }

    @Test
    @DisplayName("Пустые alias/code и sourceMetric пропускаются с warning-notice")
    void skipsBlankFields() {
        when(sourceMetricClient.fetchAll()).thenReturn(sourceMetric(
                List.of(product(" ", "https://grafana/d/a/x"), product("valid", " ")),
                List.of(),
                List.of()));

        ArtifactPreAdapter.ScanResult result = preAdapter.scanWithNotices(config());

        assertThat(result.found()).isEmpty();
        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .contains("metric_queries.preadapter.scan.blank_uid",
                        "metric_queries.preadapter.scan.blank_url",
                        "metric_queries.preadapter.scan.empty_result");
    }

    @Test
    @DisplayName("Пустой ответ даёт info-notice empty_result")
    void emitsEmptyResultNotice() {
        when(sourceMetricClient.fetchAll()).thenReturn(sourceMetric(List.of(), List.of(), List.of()));

        ArtifactPreAdapter.ScanResult result = preAdapter.scanWithNotices(config());

        assertThat(result.found()).isEmpty();
        assertThat(result.notices()).extracting(ArtifactNotice::code)
                .containsExactly("metric_queries.preadapter.scan.empty_result");
        assertThat(result.notices().get(0).level()).isEqualTo("info");
    }

    @Test
    @DisplayName("Ошибка fdm-products пробрасывается (стадия завершится failed)")
    void propagatesClientFailure() {
        when(sourceMetricClient.fetchAll()).thenThrow(new IllegalStateException("fdm-products down"));

        assertThatThrownBy(() -> preAdapter.scan(config()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fdm-products down");
    }

    private Configuration config() {
        Configuration configuration = new Configuration();
        configuration.setId(1L);
        configuration.setArtifactType("metric-queries");
        return configuration;
    }

    private SourceMetricDto sourceMetric(List<ProductMetricDto> products,
                                         List<ContainerMetricDto> containers,
                                         List<InterfaceMetricDto> interfaces) {
        SourceMetricDto dto = new SourceMetricDto();
        dto.setProducts(products);
        dto.setContainers(containers);
        dto.setInterfaces(interfaces);
        return dto;
    }

    private ProductMetricDto product(String alias, String sourceMetric) {
        ProductMetricDto dto = new ProductMetricDto();
        dto.setAlias(alias);
        dto.setSourceMetric(sourceMetric);
        return dto;
    }

    private ContainerMetricDto container(String code, String sourceMetric) {
        ContainerMetricDto dto = new ContainerMetricDto();
        dto.setCode(code);
        dto.setSourceMetric(sourceMetric);
        return dto;
    }

    private InterfaceMetricDto anInterface(String code, String sourceMetric) {
        InterfaceMetricDto dto = new InterfaceMetricDto();
        dto.setCode(code);
        dto.setSourceMetric(sourceMetric);
        return dto;
    }
}
