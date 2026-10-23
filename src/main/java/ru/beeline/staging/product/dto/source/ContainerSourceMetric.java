package ru.beeline.staging.product.dto.source;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class ContainerSourceMetric {
    private Integer id;
    private String code;
    private String productAlias;
    private String sourceMetric;
}
