/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.product.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class DiscoveredInterfaceMetricDto {
    private Long id;
    private String externalId;
    private String name;
    private String source;
    private String productAlias;
    private String sourceMetric;
}
