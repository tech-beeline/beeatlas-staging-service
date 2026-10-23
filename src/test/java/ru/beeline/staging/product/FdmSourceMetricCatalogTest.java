package ru.beeline.staging.product;

import org.junit.jupiter.api.Test;
import ru.beeline.staging.product.dto.source.ContainerSourceMetric;
import ru.beeline.staging.product.dto.source.InterfaceSourceMetric;
import ru.beeline.staging.product.dto.source.ProductSourceMetric;

import static org.assertj.core.api.Assertions.assertThat;

class FdmSourceMetricCatalogTest {

    @Test
    void buildsCompositeUids() {
        ProductSourceMetric product = new ProductSourceMetric();
        product.setId(1);
        product.setAlias("rbs");
        product.setSourceMetric("https://grafana/d/abc/x");

        ContainerSourceMetric container = new ContainerSourceMetric();
        container.setId(10);
        container.setCode("api");
        container.setProductAlias("rbs");
        container.setSourceMetric("https://grafana/d/def/y");

        InterfaceSourceMetric iface = new InterfaceSourceMetric();
        iface.setId(100);
        iface.setCode("pay");
        iface.setContainerCode("api");
        iface.setProductAlias("rbs");
        iface.setSourceMetric("https://grafana/d/ghi/z");

        assertThat(FdmSourceMetricCatalog.toProduct(product)).get()
                .extracting(FdmSourceMetricCatalog.SourceMetricEntry::uid,
                        FdmSourceMetricCatalog.SourceMetricEntry::entityType)
                .containsExactly("rbs", "product");
        assertThat(FdmSourceMetricCatalog.toContainer(container)).get()
                .extracting(FdmSourceMetricCatalog.SourceMetricEntry::uid)
                .isEqualTo("api.rbs");
        assertThat(FdmSourceMetricCatalog.toInterface(iface)).get()
                .extracting(FdmSourceMetricCatalog.SourceMetricEntry::uid,
                        FdmSourceMetricCatalog.SourceMetricEntry::entityType)
                .containsExactly("pay.api.rbs", "interface");
    }

    @Test
    void skipsContainerWithoutParent() {
        ContainerSourceMetric container = new ContainerSourceMetric();
        container.setId(10);
        container.setCode("api");
        container.setSourceMetric("https://grafana/d/def/y");

        assertThat(FdmSourceMetricCatalog.toContainer(container)).isEmpty();
    }
}
