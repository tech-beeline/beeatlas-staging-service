/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.transformer;

import ru.beeline.staging.pipeline.StageContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.dto.notice.TransformResult;

/**
 * SFDM-4236: строит по E2ESequenceSnapshot на каждую dynamic view целевой системы. Контекст паузы —
 * alias, branch, docId и все sequence прогона с деревом вызовов и match каждого узла (SFDM-4268).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StructurizrSequenceTransformer implements ArtifactTransformer {

    public static final String MODULE_CODE = "structurizr-sequence-transformer";

    private final ObjectMapper objectMapper;
    private final StructurizrDynamicViewDecomposer decomposer;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() {
        return "Maps every dynamic view of the target Structurizr software system onto an E2ESequenceSnapshot";
    }

    @Override
    public TransformResult transform(String artifactUid, String rawContent, StageContext context) throws Exception {
        JsonNode root = objectMapper.readTree(rawContent);
        JsonNode docId = context.payloadOrMissing().get("docId");
        StructurizrDynamicViewDecomposer.Result result = decomposer.decompose(root, artifactUid, context.branch(),
                docId != null && docId.isIntegralNumber() ? docId.asLong() : null);

        StructurizrE2eSnapshot snapshot = result.snapshot();
        log.info("stage=transformer, module={}, uid={}, scenarios={}, notices={}", MODULE_CODE, artifactUid,
                snapshot != null ? snapshot.getScenarios().size() : 0, result.notices().size());
        return TransformResult.of(snapshot, result.notices(), result.pauseContext());
    }
}
