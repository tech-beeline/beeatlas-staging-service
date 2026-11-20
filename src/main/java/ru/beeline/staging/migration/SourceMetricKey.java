/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.migration;

public record SourceMetricKey(
        String level,
        String productAlias,
        String containerCode,
        String entityCode,
        String rawSuffix,
        boolean guidOnly,
        boolean unresolved,
        String reason) {

    public boolean hasDecomposedKey() {
        return !unresolved && !guidOnly && entityCode != null && !entityCode.isBlank();
    }
}
