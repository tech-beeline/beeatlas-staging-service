/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.migration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.sparx.dto.SourceMetricRow;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SourceMetricKeyParserTest {

    private SourceMetricKeyParser parser(String... productAliases) {
        return new SourceMetricKeyParser(List.of(productAliases));
    }

    private SourceMetricRow row(String uid) {
        return SourceMetricRow.builder().uid(uid).alias(uid).build();
    }

    @Test
    @DisplayName("Контейнер: код контейнера может содержать точку")
    void parsesContainerCodeWithDot() {
        SourceMetricKey key = parser("ph").parse(row("nc.gateway.ph"), "container");

        assertThat(key.unresolved()).isFalse();
        assertThat(key.productAlias()).isEqualTo("ph");
        assertThat(key.rawSuffix()).isEqualTo("nc.gateway");

        SourceMetricKey resolved = parser("ph").resolveContainer(key, List.of("nc.gateway"));
        assertThat(resolved.unresolved()).isFalse();
        assertThat(resolved.containerCode()).isEqualTo("nc.gateway");
        assertThat(resolved.entityCode()).isEqualTo("nc.gateway");
    }

    @Test
    @DisplayName("Интерфейс: product alias и container code разрешаются по справочнику")
    void parsesInterfaceWithDottedProductAlias() {
        SourceMetricKey key = parser("pmd.eapi")
                .parse(row("rest_api_pocatalogbrowseservice_prod.pocatalogbrowseservice_prod.pmd.eapi"),
                        "interface");

        assertThat(key.unresolved()).isFalse();
        assertThat(key.productAlias()).isEqualTo("pmd.eapi");
        assertThat(key.rawSuffix())
                .isEqualTo("rest_api_pocatalogbrowseservice_prod.pocatalogbrowseservice_prod");

        SourceMetricKey resolved = parser("pmd.eapi")
                .resolveContainer(key, List.of("pocatalogbrowseservice_prod"));
        assertThat(resolved.unresolved()).isFalse();
        assertThat(resolved.containerCode()).isEqualTo("pocatalogbrowseservice_prod");
        assertThat(resolved.entityCode()).isEqualTo("rest_api_pocatalogbrowseservice_prod");
    }

    @Test
    @DisplayName("Интерфейс: выбирается самый длинный product alias")
    void prefersLongestProductAlias() {
        SourceMetricKey key = parser("fttb", "ct.inac.fttb")
                .parse(row("soap_inac_uss_api.usss_api.ct.inac.fttb"), "interface");

        assertThat(key.productAlias()).isEqualTo("ct.inac.fttb");
        assertThat(key.rawSuffix()).isEqualTo("soap_inac_uss_api.usss_api");
    }

    @Test
    @DisplayName("GUID-интерфейс не разбирается на составные части")
    void marksGuidOnly() {
        SourceMetricKey key = parser("ph")
                .parse(row("{F1C7C365-EBCE-4863-B98F-3CBB6A580500}"), "interface");

        assertThat(key.guidOnly()).isTrue();
        assertThat(key.unresolved()).isFalse();
        assertThat(key.entityCode()).isEqualTo("{F1C7C365-EBCE-4863-B98F-3CBB6A580500}");
    }

    @Test
    @DisplayName("Неизвестный product alias даёт unresolved")
    void marksUnresolvedWhenProductAliasNotFound() {
        SourceMetricKey key = parser("other").parse(row("iface.container.unknown"), "interface");

        assertThat(key.unresolved()).isTrue();
        assertThat(key.reason()).contains("product alias");
    }

    @Test
    @DisplayName("Неизвестный container code даёт unresolved")
    void marksUnresolvedWhenContainerCodeNotFound() {
        SourceMetricKey key = parser("product")
                .parse(row("iface.container.product"), "interface");
        SourceMetricKey resolved = parser("product").resolveContainer(key, List.of("other-container"));

        assertThat(resolved.unresolved()).isTrue();
        assertThat(resolved.reason()).contains("container code");
    }
}
