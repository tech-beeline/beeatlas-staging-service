package ru.beeline.staging.product.dto.source;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class ProductSourceMetric {
    private Integer id;
    private String alias;
    private String sourceMetric;
}
