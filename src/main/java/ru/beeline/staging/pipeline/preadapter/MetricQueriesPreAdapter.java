package ru.beeline.staging.pipeline.preadapter;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.domain.Configuration;
import ru.beeline.staging.product.FdmSourceMetricCatalog;
import ru.beeline.staging.product.FdmSourceMetricCatalog.SourceMetricEntry;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Component
@RequiredArgsConstructor
public class MetricQueriesPreAdapter implements ArtifactPreAdapter {

    public static final String MODULE_CODE = "metric-queries-preadapter";

    private final FdmSourceMetricCatalog sourceMetricCatalog;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() {
        return "Scans fdm-products GET /api/v1/source-metric for product/container/interface Grafana links";
    }

    @Override
    public List<FoundArtifact> scan(Configuration config) {
        List<SourceMetricEntry> rows = sourceMetricCatalog.list();
        log.info("fdm scan metric-queries: found {} source-metric links for configId={}",
                rows.size(), config.getId());

        List<FoundArtifact> found = new ArrayList<>();
        for (SourceMetricEntry row : rows) {
            Map<String, Object> metadata = new HashMap<>();
            metadata.put("entity_type", row.entityType());
            metadata.put("name", row.name());
            metadata.put("apiMetricTemplateUrl", row.sourceMetric());
            metadata.put("fdmId", row.fdmId());
            found.add(new FoundArtifact(row.uid(), metadata));
        }

        Map<String, Long> countByUid = found.stream()
                .collect(Collectors.groupingBy(FoundArtifact::uid, Collectors.counting()));
        countByUid.forEach((uid, count) -> {
            if (count > 1) {
                log.warn("metric-queries pre-adapter: duplicate uid={} ({} colliding fdm source-metric rows)",
                        uid, count);
            }
        });

        return found;
    }
}
