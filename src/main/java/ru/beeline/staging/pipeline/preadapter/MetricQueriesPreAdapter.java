package ru.beeline.staging.pipeline.preadapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.client.SourceMetricClient;
import ru.beeline.staging.domain.Configuration;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.product.dto.ContainerMetricDto;
import ru.beeline.staging.product.dto.DiscoveredInterfaceMetricDto;
import ru.beeline.staging.product.dto.InterfaceMetricDto;
import ru.beeline.staging.product.dto.ProductMetricDto;
import ru.beeline.staging.product.dto.SourceMetricDto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class MetricQueriesPreAdapter implements ArtifactPreAdapter {

    public static final String MODULE_CODE = "metric-queries-preadapter";

    private static final String ENTITY_PRODUCT   = "product";
    private static final String ENTITY_CONTAINER = "container";
    private static final String ENTITY_INTERFACE = "interface";
    private static final String ENTITY_DISCOVERED_INTERFACE = "discovered-interface";

    private final SourceMetricClient sourceMetricClient;
    private final ObjectMapper       objectMapper;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() {
        return "Scans fdm-products (GET /api/v1/source-metric) for products/containers/interfaces/discovered interfaces carrying source_metric";
    }

    @Override
    public List<FoundArtifact> scan(Configuration config) {
        List<ArtifactNotice> ignored = new ArrayList<>();
        return deduplicate(collect(ignored), ignored);
    }

    @Override
    public ScanResult scanWithNotices(Configuration config) {
        List<ArtifactNotice> notices = new ArrayList<>();
        List<FoundArtifact> found = deduplicate(collect(notices), notices);

        if (found.isEmpty()) {
            notices.add(notice("metric_queries.preadapter.scan.empty_result", "info",
                    "No entities with source_metric found in fdm-products", null));
        }

        log.info("fdm-products scan metric-queries: found {} artifact(s) for configId={}",
                found.size(), config.getId());
        return new ScanResult(found, notices);
    }

    private List<FoundArtifact> collect(List<ArtifactNotice> notices) {
        SourceMetricDto response = sourceMetricClient.fetchAll();
        List<FoundArtifact> result = new ArrayList<>();

        for (ProductMetricDto product : nullSafe(response.getProducts())) {
            addArtifact(product.getAlias(), ENTITY_PRODUCT, product.getSourceMetric(),
                    product.getAlias(), result, notices);
        }
        for (ContainerMetricDto container : nullSafe(response.getContainers())) {
            addArtifact(container.getCode(), ENTITY_CONTAINER, container.getSourceMetric(),
                    container.getCode(), result, notices);
        }
        for (InterfaceMetricDto anInterface : nullSafe(response.getInterfaces())) {
            addArtifact(anInterface.getCode(), ENTITY_INTERFACE, anInterface.getSourceMetric(),
                    anInterface.getCode(), result, notices);
        }
        for (DiscoveredInterfaceMetricDto discovered : nullSafe(response.getDiscoveredInterfaces())) {
            addArtifact(discovered.getExternalId(), ENTITY_DISCOVERED_INTERFACE, discovered.getSourceMetric(),
                    discovered.getName(), result, notices);
        }
        return result;
    }

    private void addArtifact(String rawUid, String entityType, String rawUrl, String rawName,
                             List<FoundArtifact> result, List<ArtifactNotice> notices) {
        String uid = trimToNull(rawUid);
        if (uid == null) {
            notices.add(notice("metric_queries.preadapter.scan.blank_uid", "warning",
                    "Entity without alias/code skipped: entity_type=" + entityType, null));
            return;
        }

        String url = trimToNull(rawUrl);
        if (url == null) {
            notices.add(notice("metric_queries.preadapter.scan.blank_url", "warning",
                    "Entity without sourceMetric skipped: uid=" + uid, uid));
            return;
        }

        String name = trimToNull(rawName);
        if (name == null) {
            name = uid;
        }

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("entity_type", entityType);
        metadata.put("name", name);
        metadata.put("apiMetricTemplateUrl", url);
        result.add(new FoundArtifact(uid, metadata));
    }

    private List<FoundArtifact> deduplicate(List<FoundArtifact> artifacts, List<ArtifactNotice> notices) {
        Map<String, FoundArtifact> byUid = new LinkedHashMap<>();
        for (FoundArtifact artifact : artifacts) {
            FoundArtifact existing = byUid.putIfAbsent(artifact.uid(), artifact);
            if (existing == null) {
                continue;
            }
            Object keptType = existing.metadata().get("entity_type");
            Object droppedType = artifact.metadata().get("entity_type");
            String message = "duplicate uid=" + artifact.uid() + " (" + droppedType
                    + " dropped, " + keptType + " kept)";
            notices.add(notice("metric_queries.preadapter.scan.duplicate_uid", "warning", message, artifact.uid()));
            log.warn("metric-queries pre-adapter: {}", message);
        }
        return new ArrayList<>(byUid.values());
    }

    private static <T> List<T> nullSafe(List<T> list) {
        return list != null ? list : List.of();
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private ArtifactNotice notice(String code, String level, String message, String entityUid) {
        return new ArtifactNotice(null, null, code, level, "validation",
                null, null, entityUid, null, message, detailsJson(message), null, null, null, null);
    }

    private String detailsJson(String message) {
        try {
            return objectMapper.writeValueAsString(Map.of("message", message));
        } catch (Exception e) {
            return "{}";
        }
    }
}
