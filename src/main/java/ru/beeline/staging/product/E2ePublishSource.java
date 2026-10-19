/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.product;

public enum E2ePublishSource {

    SPARX,
    PLANTUML,
    STRUCTURIZR;

    public static final String E2E_PLANTUML_ARTIFACT_TYPE = "e2e-plantuml";
    public static final String STRUCTURIZR_SEQUENCE_ARTIFACT_TYPE = "structurizr-sequence";

    public static E2ePublishSource forArtifactType(String artifactType) {
        if (E2E_PLANTUML_ARTIFACT_TYPE.equals(artifactType)) {
            return PLANTUML;
        }
        if (STRUCTURIZR_SEQUENCE_ARTIFACT_TYPE.equals(artifactType)) {
            return STRUCTURIZR;
        }
        return SPARX;
    }
}
