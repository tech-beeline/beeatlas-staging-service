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
public class ContainerWithInterfacesSummary {
    private Integer id;
    private String name;
    private String code;
    private List<ProductInterfaceSummary> interfaces = new ArrayList<>();
}
