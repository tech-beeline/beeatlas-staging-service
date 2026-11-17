/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.sparx.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SourceMetricRow {
    private Long objectId;
    private String eaGuid;
    private String name;
    private String alias;
    private String stereotype;
    private String objectType;
    private String uid;
    private String apiMetricTemplate;
    private String contextComponentName;
    private String contextComponentAlias;
    private String contextPackageName;
    private String contextParentPackageName;
}
