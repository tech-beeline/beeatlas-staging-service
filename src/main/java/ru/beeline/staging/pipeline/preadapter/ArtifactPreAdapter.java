/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.preadapter;

import ru.beeline.staging.domain.Configuration;
import ru.beeline.staging.dto.notice.ArtifactNotice;

import java.util.List;
import java.util.Map;

public interface ArtifactPreAdapter {

    String moduleCode();

    String description();

    List<FoundArtifact> scan(Configuration config);

    /**
     * Scan that may additionally produce scan-level notices (not tied to an artifact raw data ref).
     * Implementations that do not emit notices can rely on the default.
     */
    default ScanResult scanWithNotices(Configuration config) {
        return new ScanResult(scan(config), List.of());
    }

    record FoundArtifact(String uid, Map<String, Object> metadata) {}

    record ScanResult(List<FoundArtifact> found, List<ArtifactNotice> notices) {}
}
