/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.validator;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.client.ArchitectGraphClient;
import ru.beeline.staging.dto.notice.ValidateResult;
import ru.beeline.staging.pipeline.StageContext;

@Slf4j
@Component
@RequiredArgsConstructor
public class StructurizrArchitectureValidator implements ArtifactValidator {

    public static final String MODULE_CODE = "structurizr-architecture-validator";

    private final ArchitectGraphClient architectGraphClient;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() { return "Validates the workspace.json via architect-graph-service and matches workspaceCmdb with the run mnemonic"; }

    @Override
    public ValidateResult validate(String artifactUid, String rawContent, StageContext context) {
        long docId = requireDocId(artifactUid, context);

        ArchitectGraphClient.WorkspaceValidation result = architectGraphClient.validateWorkspace(docId);
        String workspaceCmdb = result.getWorkspaceCmdb() == null ? "" : result.getWorkspaceCmdb().strip();
        String mnemonic = artifactUid == null ? "" : artifactUid.strip();

        if (workspaceCmdb.isEmpty() || !workspaceCmdb.equalsIgnoreCase(mnemonic)) {
            throw new IllegalStateException("workspace_cmdb документа (" + workspaceCmdb
                    + ") не совпадает с мнемоникой прогона (" + mnemonic + "): docId=" + docId);
        }

        log.info("Workspace docId={} passed graph validation for uid={}: workspaceCmdb={}",
                docId, artifactUid, result.getWorkspaceCmdb());
        return ValidateResult.empty();
    }

    private long requireDocId(String artifactUid, StageContext context) {
        JsonNode docId = context.payloadOrMissing().get("docId");
        if (docId == null || docId.isNull() || !docId.canConvertToLong()) {
            throw new IllegalStateException("В payload нет числового docId для uid=" + artifactUid);
        }
        return docId.asLong();
    }
}
