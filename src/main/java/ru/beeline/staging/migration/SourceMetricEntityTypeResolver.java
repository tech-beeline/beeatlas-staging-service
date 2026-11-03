/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.migration;

import ru.beeline.staging.sparx.dto.SourceMetricRow;

public final class SourceMetricEntityTypeResolver {

    public static final String PRODUCT = "product";
    public static final String CONTAINER = "container";
    public static final String INTERFACE = "interface";
    public static final String OBJECT = "object";

    private SourceMetricEntityTypeResolver() {
    }

    public static String resolve(SourceMetricRow row) {
        return resolve(row.getStereotype(), row.getObjectType());
    }

    public static String resolve(String stereotype, String objectType) {
        if ("softwareSystem".equals(stereotype)) {
            return PRODUCT;
        }
        if ("C4_Container".equals(stereotype)) {
            return CONTAINER;
        }
        if ("Interface".equals(objectType)) {
            return INTERFACE;
        }
        return OBJECT;
    }

    public static boolean isSupported(String entityType) {
        return PRODUCT.equals(entityType) || CONTAINER.equals(entityType) || INTERFACE.equals(entityType);
    }
}
