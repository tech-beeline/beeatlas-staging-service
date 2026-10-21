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

@Slf4j
@Component
@RequiredArgsConstructor
public class StructurizrArchitectureAdapter implements ArtifactAdapter {

    public static final String MODULE_CODE = "structurizr-architecture-adapter";
    public static final String TYPE = "structurizr-architecture";

    private static final String DEFAULT_SOURCE_CODE = "beeatlas-ui";

    private final DocumentServiceClient documentServiceClient;
    private final RawDataRefRepository rawDataRefRepository;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() { return "Downloads the Structurizr workspace.json from document-service by payload.docId"; }

    @Override
    public Map<String, Object> load(String artifactUid, String sourceId, StageContext context) throws Exception {
        long docId = requireDocId(artifactUid, context);
        String body = documentServiceClient.fetchContent(docId);
        if (body == null || body.isBlank()) {
            throw new IllegalStateException("Пустое тело документа workspace.json: uid=" + artifactUid
                    + " docId=" + docId);
        }

        byte[] content = body.getBytes(StandardCharsets.UTF_8);
        String contentHash = sha256(content);

        RawDataRefRepository.UpsertResult result = rawDataRefRepository.upsertByContentHash(
                artifactUid, TYPE, resolveSourceCode(sourceId, context), "json", content, contentHash, content.length);

        long refId = result.getId();
        boolean inserted = Boolean.TRUE.equals(result.getInserted());
        if (inserted) {
            log.info("Stored Structurizr workspace uid={}, docId={}, rawDataRefId={}, bytes={}",
                    artifactUid, docId, refId, content.length);
        } else {
            log.info("Structurizr workspace unchanged for uid={}, docId={}, reusing rawDataRefId={}",
                    artifactUid, docId, refId);
        }

        return Map.of("rawDataRefId", refId, "contentHash", contentHash, "skipped", !inserted);
    }

    private long requireDocId(String artifactUid, StageContext context) {
        JsonNode docId = context.payloadOrMissing().get("docId");
        if (docId == null || docId.isNull() || !docId.canConvertToLong()) {
            throw new IllegalStateException("В payload нет числового docId для uid=" + artifactUid);
        }
        return docId.asLong();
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
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
