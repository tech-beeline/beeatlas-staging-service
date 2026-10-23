package ru.beeline.staging.product.dto.source;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.List;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class SourceMetricResponse {
    private List<ProductSourceMetric> products;
    private List<ContainerSourceMetric> containers;
    private List<InterfaceSourceMetric> interfaces;
}
