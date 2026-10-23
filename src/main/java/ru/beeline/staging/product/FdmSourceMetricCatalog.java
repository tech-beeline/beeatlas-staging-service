package ru.beeline.staging.product;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import ru.beeline.staging.client.ProductServiceClient;
import ru.beeline.staging.product.dto.source.ContainerSourceMetric;
import ru.beeline.staging.product.dto.source.InterfaceSourceMetric;
import ru.beeline.staging.product.dto.source.ProductSourceMetric;
import ru.beeline.staging.product.dto.source.SourceMetricResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Снимок GET /api/v1/source-metric с composite uid, который ищет dashboard enrich.
 */
@Slf4j
@Service
public class FdmSourceMetricCatalog {

    private final ProductServiceClient productServiceClient;

    public FdmSourceMetricCatalog(ProductServiceClient productServiceClient) {
        this.productServiceClient = productServiceClient;
    }

    public List<SourceMetricEntry> list() {
        SourceMetricResponse response = productServiceClient.getSourceMetrics();
        List<SourceMetricEntry> entries = new ArrayList<>();
        if (response.getProducts() != null) {
            for (ProductSourceMetric product : response.getProducts()) {
                toProduct(product).ifPresent(entries::add);
            }
        }
        if (response.getContainers() != null) {
            for (ContainerSourceMetric container : response.getContainers()) {
                toContainer(container).ifPresent(entries::add);
            }
        }
        if (response.getInterfaces() != null) {
            for (InterfaceSourceMetric iface : response.getInterfaces()) {
                toInterface(iface).ifPresent(entries::add);
            }
        }
        return entries;
    }

    public Optional<SourceMetricEntry> findByUid(String uid) {
        if (uid == null || uid.isBlank()) {
            return Optional.empty();
        }
        return list().stream().filter(entry -> uid.equals(entry.uid())).findFirst();
    }

    static Optional<SourceMetricEntry> toProduct(ProductSourceMetric product) {
        if (product == null || isBlank(product.getSourceMetric()) || isBlank(product.getAlias())) {
            return Optional.empty();
        }
        return Optional.of(new SourceMetricEntry(
                "product", product.getAlias(), product.getAlias(), product.getSourceMetric(), product.getId()));
    }

    static Optional<SourceMetricEntry> toContainer(ContainerSourceMetric container) {
        if (container == null || isBlank(container.getSourceMetric())
                || isBlank(container.getCode()) || isBlank(container.getProductAlias())) {
            if (container != null && !isBlank(container.getSourceMetric())) {
                log.warn("Skip container source-metric id={}: code or productAlias is empty", container.getId());
            }
            return Optional.empty();
        }
        String uid = container.getCode() + "." + container.getProductAlias();
        return Optional.of(new SourceMetricEntry(
                "container", uid, container.getCode(), container.getSourceMetric(), container.getId()));
    }

    static Optional<SourceMetricEntry> toInterface(InterfaceSourceMetric iface) {
        if (iface == null || isBlank(iface.getSourceMetric())
                || isBlank(iface.getCode()) || isBlank(iface.getContainerCode()) || isBlank(iface.getProductAlias())) {
            if (iface != null && !isBlank(iface.getSourceMetric())) {
                log.warn("Skip interface source-metric id={}: code, containerCode or productAlias is empty", iface.getId());
            }
            return Optional.empty();
        }
        String uid = iface.getCode() + "." + iface.getContainerCode() + "." + iface.getProductAlias();
        return Optional.of(new SourceMetricEntry(
                "interface", uid, iface.getCode(), iface.getSourceMetric(), iface.getId()));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public record SourceMetricEntry(String entityType, String uid, String name, String sourceMetric, Integer fdmId) {}
}
