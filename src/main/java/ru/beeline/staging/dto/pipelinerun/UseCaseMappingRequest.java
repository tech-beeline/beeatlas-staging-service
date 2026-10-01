/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.dto.pipelinerun;

import lombok.Data;

@Data
public class UseCaseMappingRequest {

    public static final String MAP_EXISTING = "map_existing";
    public static final String PLANNED = "planned";
    public static final String PRODUCT = "product";

    private String type;
    private String operationId;
    private Operation operation;
    private String participant;
    private String productAlias;

    @Data
    public static class Operation {
        private String productAlias;
        private String type;
        private String path;
    }
}
