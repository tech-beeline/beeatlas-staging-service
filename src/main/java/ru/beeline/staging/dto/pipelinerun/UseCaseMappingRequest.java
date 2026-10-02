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
    private ConnectionOperation connectionOperation;
    private String participant;
    private String productAlias;

    @Data
    public static class ConnectionOperation {
        private Integer id;
        private Integer interfaceId;
        private String operationType;
        private String operationName;
        private String interfaceCode;
        private String containerCode;
        private String productAlias;
    }
}
