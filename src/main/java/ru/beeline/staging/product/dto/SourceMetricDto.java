/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.product.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class SourceMetricDto {
    private List<ProductMetricDto> products = new ArrayList<>();
    private List<ContainerMetricDto> containers = new ArrayList<>();
    private List<InterfaceMetricDto> interfaces = new ArrayList<>();
    private List<DiscoveredInterfaceMetricDto> discoveredInterfaces = new ArrayList<>();
}
