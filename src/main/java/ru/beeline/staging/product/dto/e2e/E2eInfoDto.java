/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.product.dto.e2e;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

@Data
public class E2eInfoDto {
    private String uid;
    private String name;
    private String description;
    private String biStepCode;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String productAlias;
}
