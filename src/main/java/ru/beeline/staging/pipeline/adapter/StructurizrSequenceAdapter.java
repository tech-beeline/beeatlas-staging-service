/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.adapter;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.client.DocumentServiceClient;
import ru.beeline.staging.pipeline.StageContext;
import ru.beeline.staging.repository.RawDataRefRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * SFDM-4236: workspace Structurizr приходит из document-service по payload.docId — так же, как
 * PlantUmlE2EAdapter берёт текст документа. structurizrApiUrl продукта и список продуктов не читаются.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StructurizrSequenceAdapter implements ArtifactAdapter {

    public static final String MODULE_CODE = "structurizr-sequence-adapter";
    public static final String TYPE        = "structurizr-sequence";

    private static final String DEFAULT_SOURCE_CODE = "beeatlas-ui";

    private final DocumentServiceClient documentServiceClient;
    private final RawDataRefRepository  rawDataRefRepository;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() { return "Accepts a Structurizr workspace JSON from document-service by payload.docId"; }

    @Override
    public Map<String, Object> load(String artifactUid, String sourceId, StageContext context) throws Exception {
        JsonNode docId = context.payloadOrMissing().get("docId");
        if (docId == null || !docId.isIntegralNumber()) {
            throw new IllegalStateException("payload.docId is missing or not an integer for uid=" + artifactUid);
        }

        String workspaceJson = documentServiceClient.fetchContent(docId.asLong());
        if (workspaceJson == null || workspaceJson.isBlank()) {
            throw new IllegalStateException("document-service returned an empty Structurizr workspace: uid="
                    + artifactUid + " docId=" + docId.asLong());
        }

        byte[] content = workspaceJson.getBytes(StandardCharsets.UTF_8);
        String contentHash = sha256(content);

        RawDataRefRepository.UpsertResult result = rawDataRefRepository.upsertByContentHash(
                artifactUid, TYPE, resolveSourceCode(sourceId, context), "json", content, contentHash, content.length);
        long refId = result.getId();
        boolean inserted = Boolean.TRUE.equals(result.getInserted());
        if (inserted) {
            log.info("Stored Structurizr workspace uid={}, docId={}, rawDataRefId={}, bytes={}",
                    artifactUid, docId.asLong(), refId, content.length);
        } else {
            log.info("Structurizr workspace unchanged for uid={}, docId={}, reusing rawDataRefId={}",
                    artifactUid, docId.asLong(), refId);
        }

        return Map.of("rawDataRefId", refId, "contentHash", contentHash, "skipped", !inserted);
    }

    private String resolveSourceCode(String sourceId, StageContext context) {
        if (context.sourceCode() != null && !context.sourceCode().isBlank()) {
            return context.sourceCode();
        }
        return sourceId != null && !sourceId.isBlank() ? sourceId : DEFAULT_SOURCE_CODE;
    }

    private static String sha256(byte[] bytes) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder hex = new StringBuilder(64);
            for (byte b : hash) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
