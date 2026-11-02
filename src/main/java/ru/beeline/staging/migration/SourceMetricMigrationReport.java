/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.migration;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SourceMetricMigrationReport {
    private boolean dryRun;
    private boolean successful;
    private boolean currentStateAvailable;
    private String startedAt;
    private String completedAt;
    @Builder.Default
    private Map<String, Integer> summary = new LinkedHashMap<>();
    @Builder.Default
    private List<SourceMetricMigrationItem> items = List.of();
    @Builder.Default
    private List<SourceMetricMigrationError> errors = List.of();
    private String snapshotPath;
    private String reportPath;
    private String csvPath;
    private String reconciliationError;
}
