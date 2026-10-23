package ru.beeline.staging.product.dto.source;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class InterfaceSourceMetric {
    private Integer id;
    private String code;
    private String containerCode;
    private String productAlias;
    private String sourceMetric;
}
