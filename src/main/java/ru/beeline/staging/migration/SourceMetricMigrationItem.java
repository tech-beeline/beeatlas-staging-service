/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.migration;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SourceMetricMigrationItem {
    private Long eaObjectId;
    private String eaGuid;
    private String eaName;
    private String level;
    private String uid;
    private String url;
    private Long targetId;
    private String targetType;
    private String oldValue;
    private String newValue;
    private String status;
    private String outcome;
    private boolean success;
    private boolean applied;
    private Boolean verified;
    private String reason;
}
