/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.transformer;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * Канонический снимок прогона structurizr-sequence: по одному E2ESequenceSnapshot на dynamic view
 * целевой системы. Saver сохраняет каждый снимок тем же E2eCanonicalSnapshotSaver, что и e2e.
 */
@Data
public class StructurizrE2eSnapshot {

    private List<E2ESequenceSnapshot> scenarios = new ArrayList<>();
}
