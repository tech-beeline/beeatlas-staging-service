/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.migration;

public enum SourceMetricMigrationStatus {
    CREATE,
    OVERWRITE,
    UNCHANGED,
    SKIP_UNSUPPORTED_LEVEL,
    SKIP_ENTITY_NOT_FOUND,
    SKIP_INVALID_URL,
    SKIP_CONFLICT,
    SKIP_DUPLICATE,
    SKIP_LOOKUP_FAILED,
    SKIP_CURRENT_STATE_UNAVAILABLE,
    SKIP_SNAPSHOT_FAILED,
    WRITE_FAILED
}
