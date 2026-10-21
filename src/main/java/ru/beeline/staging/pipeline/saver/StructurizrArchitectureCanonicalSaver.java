/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.saver;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.beeline.staging.domain.ArtifactBatch;
import ru.beeline.staging.domain.canonical.ContainerVersion;
import ru.beeline.staging.domain.canonical.InterfaceVersion;
import ru.beeline.staging.domain.canonical.ProductVersion;
import ru.beeline.staging.dto.notice.SaveResult;
import ru.beeline.staging.pipeline.transformer.StructurizrArchitectureSnapshot;
import ru.beeline.staging.service.PipelineRunService;
import ru.beeline.staging.service.RunBranchResolver;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Пишет снимок выгрузки архитектуры в существующий канон staging: продукт, контейнеры, интерфейсы,
 * операции и технические возможности на ветку прогона. Технологии лежат в json_data версии продукта.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StructurizrArchitectureCanonicalSaver implements ArtifactSaver {

    public static final String MODULE_CODE = "structurizr-architecture-saver";

    private final ProductMatchService        productMatchService;
    private final ContainerMatchService      containerMatchService;
    private final InterfaceMatchService      interfaceMatchService;
    private final OperationMatchService      operationMatchService;
    private final TechCapabilityMatchService techCapabilityMatchService;
    private final PipelineRunService         pipelineRunService;
    private final RunBranchResolver          runBranchResolver;
    private final ObjectMapper               objectMapper;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() { return "Persists the Structurizr architecture snapshot (product/containers/interfaces/operations/tech capabilities) into the canonical model"; }

    @Override
    @Transactional
    public SaveResult save(String artifactUid, String artifactType, long rawDataRefId,
                            Long runId, String canonicalSnapshotJson) throws Exception {
        if (canonicalSnapshotJson == null || canonicalSnapshotJson.isBlank()) {
            throw new IllegalStateException("No canonicalSnapshotJson present for uid=" + artifactUid
                    + " — transformer stage did not produce one");
        }
        StructurizrArchitectureSnapshot snapshot =
                objectMapper.readValue(canonicalSnapshotJson, StructurizrArchitectureSnapshot.class);
        if (snapshot.getProduct() == null || snapshot.getProduct().getUid() == null) {
            throw new IllegalStateException("Snapshot for uid=" + artifactUid + " has no product");
        }

        int interfacesCount = snapshot.getContainers().stream().mapToInt(c -> c.getInterfaces().size()).sum();
        int operationsCount = snapshot.getContainers().stream()
                .flatMap(c -> c.getInterfaces().stream())
                .mapToInt(i -> i.getMethods().size()).sum();
        ArtifactBatch batch = pipelineRunService.createBatch(artifactUid, artifactType, runId, rawDataRefId,
                0, interfacesCount, operationsCount, 1, snapshot.getContainers().size());
        Long batchId = batch.getId();
        String branch = runBranchResolver.resolve(runId);

        StructurizrArchitectureSnapshot.ProductDraft product = snapshot.getProduct();
        Map<String, Object> productAttrs = new HashMap<>();
        if (!snapshot.getTechnologies().isEmpty()) {
            productAttrs.put("technologies", snapshot.getTechnologies());
        }
        ProductVersion productVersion = productMatchService.matchOrCreate(
                product.getUid(), null, product.getName(), product.getDescription(), product.getAuthor(),
                productAttrs.isEmpty() ? null : productAttrs, null, rawDataRefId, batchId, branch);

        int interfacesSaved = 0;
        int operationsSaved = 0;
        for (StructurizrArchitectureSnapshot.ContainerDraft container : snapshot.getContainers()) {
            ContainerVersion containerVersion = containerMatchService.matchOrCreate(
                    container.getCode(), container.getExtUid(), container.getName(), container.getVersion(),
                    container.getDescription(), null, productVersion.getId(), null, rawDataRefId, batchId, branch);

            for (StructurizrArchitectureSnapshot.InterfaceDraft iface : container.getInterfaces()) {
                InterfaceVersion interfaceVersion = interfaceMatchService.matchOrCreate(
                        iface.getCode(), iface.getExtUid(), iface.getProtocol(), iface.getName(),
                        iface.getSpecification(), iface.getVersion(), iface.getDescription(), null,
                        attrsOf("capability_code", iface.getCapabilityCode()),
                        containerVersion.getId(), null, rawDataRefId, batchId, branch);
                interfacesSaved++;

                for (StructurizrArchitectureSnapshot.MethodDraft method : iface.getMethods()) {
                    // type операции в каноне не заполняется: в теле PUT publish_system_relations type — пустая строка
                    operationMatchService.matchOrCreate(
                            iface.getCode() + "|" + method.getName(), method.getName(), method.getName(), null,
                            method.getRps(), method.getLatency(), method.getErrorRate(),
                            method.getDescription(), null, null,
                            interfaceVersion, null, rawDataRefId, batchId, branch,
                            null, null, null,
                            attrsOf("capability_code", method.getCapabilityCode()));
                    operationsSaved++;
                }
            }
        }

        int capabilitiesSaved = 0;
        for (StructurizrArchitectureSnapshot.CapabilityDraft capability : snapshot.getCapabilities()) {
            Map<String, Object> attrs = new LinkedHashMap<>();
            if (capability.getAuthor() != null) attrs.put("author", capability.getAuthor());
            if (capability.getOwner() != null) attrs.put("owner", capability.getOwner());
            if (capability.getStatus() != null) attrs.put("status", capability.getStatus());
            if (!capability.getParents().isEmpty()) attrs.put("parents", capability.getParents());
            if (capability.getVersion() != null) attrs.put("version", capability.getVersion());
            if (capability.getGoalFrom() != null) attrs.put("goal_from", capability.getGoalFrom());
            if (capability.getGoalTo() != null) attrs.put("goal_to", capability.getGoalTo());
            attrs.put("target_system_code", product.getUid());
            techCapabilityMatchService.matchOrCreate(
                    product.getUid() + "." + capability.getCode(), capability.getExtUid(),
                    capability.getName(), capability.getDescription(), attrs,
                    null, rawDataRefId, batchId, branch);
            capabilitiesSaved++;
        }

        log.info("Saved architecture canonical model for uid={}: productId={} containers={} interfaces={} " +
                        "operations={} techCapabilities={} technologies={}",
                artifactUid, productVersion.getProductId(), snapshot.getContainers().size(), interfacesSaved,
                operationsSaved, capabilitiesSaved, snapshot.getTechnologies().size());

        return SaveResult.of(Map.of(
                "batchId", batchId,
                "productId", productVersion.getProductId(),
                "containersSaved", snapshot.getContainers().size(),
                "interfacesSaved", interfacesSaved,
                "operationsSaved", operationsSaved,
                "techCapabilitiesSaved", capabilitiesSaved,
                "technologiesSaved", snapshot.getTechnologies().size()));
    }

    private static Map<String, Object> attrsOf(String key, Object value) {
        return value == null ? null : Map.of(key, value);
    }
}
