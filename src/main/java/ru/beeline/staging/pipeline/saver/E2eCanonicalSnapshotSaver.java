/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.saver;

import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.beeline.staging.domain.ArtifactBatch;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.canonical.BiStepVersion;
import ru.beeline.staging.domain.canonical.ContainerVersion;
import ru.beeline.staging.domain.canonical.E2eScenarioVersion;
import ru.beeline.staging.domain.canonical.InterfaceVersion;
import ru.beeline.staging.domain.canonical.OperationRelationVersion;
import ru.beeline.staging.domain.canonical.OperationVersion;
import ru.beeline.staging.domain.canonical.ProductVersion;
import ru.beeline.staging.pipeline.transformer.E2ESequenceSnapshot;
import ru.beeline.staging.repository.ConfigurationRepository;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.SourceSystemRepository;
import ru.beeline.staging.repository.canonical.OperationRelationVersionRepository;
import ru.beeline.staging.repository.canonical.ProductRepository;
import ru.beeline.staging.repository.canonical.ProductVersionRepository;
import ru.beeline.staging.service.PipelineRunService;
import ru.beeline.staging.service.RawDataContextService;
import ru.beeline.staging.service.RunBranchResolver;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class E2eCanonicalSnapshotSaver {

    private final OperationRelationVersionRepository operationRelationVersionRepository;
    private final ProductRepository                  productRepository;
    private final ProductVersionRepository           productVersionRepository;
    private final BiStepMatchService                 biStepMatchService;
    private final E2eScenarioMatchService            e2eScenarioMatchService;
    private final ProductMatchService                productMatchService;
    private final ContainerMatchService              containerMatchService;
    private final InterfaceMatchService              interfaceMatchService;
    private final OperationMatchService               operationMatchService;
    private final PipelineRunService                 pipelineRunService;
    private final PipelineRunRepository              pipelineRunRepository;
    private final RunBranchResolver                  runBranchResolver;
    private final ConfigurationRepository             configurationRepository;
    private final SourceSystemRepository              sourceSystemRepository;
    private final RawDataContextService               rawDataContextService;

    @Transactional
    public SaveStats saveSnapshot(E2ESequenceSnapshot snapshot, Long rawDataRefId,
                                   Long runId, String artifactUid, String artifactType) {
        return saveSnapshots(List.of(snapshot), rawDataRefId, runId, artifactUid, artifactType);
    }


    @Transactional
    public SaveStats saveSnapshots(List<E2ESequenceSnapshot> snapshots, Long rawDataRefId,
                                   Long runId, String artifactUid, String artifactType) {
        if (snapshots == null || snapshots.isEmpty()) {
            throw new IllegalStateException("No e2e snapshots to save for uid=" + artifactUid);
        }
        String sourceCode = resolveSourceCode(runId);
        String branch = runBranchResolver.resolve(runId);

        ArtifactBatch batch = pipelineRunService.createBatch(
                artifactUid, artifactType, runId, rawDataRefId,
                snapshots.stream().mapToInt(s -> s.getBiSteps().size()).sum(),
                snapshots.stream().mapToInt(s -> s.getInterfaces().size()).sum(),
                snapshots.stream().mapToInt(s -> s.getOperations().size()).sum(),
                snapshots.stream().mapToInt(s -> s.getProducts().size()).sum(),
                snapshots.stream().mapToInt(s -> s.getContainers().size()).sum());

        SaveStats total = new SaveStats();
        total.setBatchId(batch.getId());
        for (E2ESequenceSnapshot snapshot : snapshots) {
            SaveStats stats = saveInto(snapshot, batch.getId(), rawDataRefId, artifactUid, sourceCode, branch);
            total.setProductsSaved(total.getProductsSaved() + stats.getProductsSaved());
            total.setContainersSaved(total.getContainersSaved() + stats.getContainersSaved());
            total.setInterfacesSaved(total.getInterfacesSaved() + stats.getInterfacesSaved());
            total.setOperationsSaved(total.getOperationsSaved() + stats.getOperationsSaved());
            total.setBiStepsSaved(total.getBiStepsSaved() + stats.getBiStepsSaved());
            total.setOperationRelationsSaved(total.getOperationRelationsSaved() + stats.getOperationRelationsSaved());
            total.setE2eScenarioId(stats.getE2eScenarioId());
            total.setScenariosSaved(total.getScenariosSaved() + 1);
        }
        return total;
    }

    private SaveStats saveInto(E2ESequenceSnapshot snapshot, Long batchId, Long rawDataRefId, String artifactUid,
                               String sourceCode, String branch) {
        LocalDateTime now = LocalDateTime.now();

        Map<String, ProductVersion> productVersionsByUid = new HashMap<>();
        for (E2ESequenceSnapshot.ProductDraft draft : snapshot.getProducts()) {
            ProductVersion version = productMatchService.matchOrCreate(
                    draft.getUid(), draft.getExtUid(), draft.getName(), null, null,
                    draft.getContext(), rawDataRefId, batchId, branch);
            productVersionsByUid.put(draft.getUid(), version);
        }

        Map<String, ContainerVersion> containerVersionsByUid = new HashMap<>();
        for (E2ESequenceSnapshot.ContainerDraft draft : snapshot.getContainers()) {
            ProductVersion productVersion = resolveProductVersion(draft.getProductUid(), productVersionsByUid);
            ContainerVersion version = containerMatchService.matchOrCreate(
                    draft.getUid(), draft.getExtUid(), draft.getName(), null, null, null,
                    productVersion != null ? productVersion.getId() : null,
                    draft.getContext(), rawDataRefId, batchId, branch);
            containerVersionsByUid.put(draft.getUid(), version);
        }

        Map<String, InterfaceVersion> interfaceVersionsByUid = new HashMap<>();
        for (E2ESequenceSnapshot.InterfaceDraft draft : snapshot.getInterfaces()) {
            ContainerVersion containerVersion = draft.getContainerUid() != null
                    ? containerVersionsByUid.get(draft.getContainerUid())
                    : null;
            InterfaceVersion version = interfaceMatchService.matchOrCreate(
                    draft.getUid(), draft.getExtUid(), draft.getProtocol(), draft.getName(),
                    null, null, null, null,
                    containerVersion != null ? containerVersion.getId() : null,
                    draft.getContext(), rawDataRefId, batchId, branch);
            interfaceVersionsByUid.put(draft.getUid(), version);
        }

        Map<String, OperationVersion> operationVersionsByExtUid = new HashMap<>();
        for (E2ESequenceSnapshot.OperationDraft draft : snapshot.getOperations()) {
            InterfaceVersion ifaceVersion = draft.getInterfaceUid() != null
                    ? interfaceVersionsByUid.get(draft.getInterfaceUid())
                    : null;
            OperationVersion version = operationMatchService.matchOrCreate(
                    draft.getExtUid(), draft.getExtUid(), draft.getName(), draft.getType(),
                    draft.getRps(), draft.getLatency(), draft.getErrorRate(),
                    null, null, null,
                    ifaceVersion, draft.getContext(), rawDataRefId, batchId, branch,
                    draft.getConnectionOperationId(), draft.getConnectionInterfaceId(), draft.getMatchedOperation());
            operationVersionsByExtUid.put(draft.getExtUid(), version);
        }

        Map<String, BiStepVersion> biStepVersionsByUid = new HashMap<>();
        for (E2ESequenceSnapshot.BiStepDraft draft : snapshot.getBiSteps()) {
            BiStepVersion version = biStepMatchService.matchOrCreate(
                    draft.getUid(), draft.getName(), draft.getRps(), draft.getLatency(), draft.getErrorRate(),
                    draft.getExtUid(), sourceCode, draft.getContext(), rawDataRefId, batchId, branch);
            biStepVersionsByUid.put(draft.getUid(), version);
        }

        E2ESequenceSnapshot.E2eScenarioDraft scenarioDraft = snapshot.getE2eScenario();
        if (scenarioDraft == null) {
            throw new IllegalStateException("Snapshot for uid=" + artifactUid + " has no e2e_scenario — validator/transformer should have rejected this earlier");
        }
        BiStepVersion linkedBiStep = scenarioDraft.getBiStepUid() != null ? biStepVersionsByUid.get(scenarioDraft.getBiStepUid()) : null;
        E2eScenarioVersion scenarioVersion = e2eScenarioMatchService.matchOrCreate(
                scenarioDraft.getUid(), scenarioDraft.getExtUid(), scenarioDraft.getName(), scenarioDraft.getDescription(),
                linkedBiStep != null ? linkedBiStep.getId() : null,
                scenarioDraft.getContext(), rawDataRefId, batchId, branch);

        int operationRelationsSaved = 0;
        for (E2ESequenceSnapshot.OperationRelationDraft draft : snapshot.getOperationRelations()) {
            OperationVersion callee = operationVersionsByExtUid.get(draft.getCalleeOperationExtUid());
            if (callee == null) {
                log.warn("Skipping operation_relation: missing callee={}", draft.getCalleeOperationExtUid());
                continue;
            }
            OperationVersion caller = draft.getCallerOperationExtUid() != null
                    ? operationVersionsByExtUid.get(draft.getCallerOperationExtUid())
                    : null;

            OperationRelationVersion relation = new OperationRelationVersion();
            relation.setOperationVersionId(caller != null ? caller.getId() : null);
            relation.setRelatedOperationVersionId(callee.getId());
            Map<String, Object> relationAttrs = new HashMap<>();
            if (draft.getCallOrder() != null) {
                relationAttrs.put("call_order", draft.getCallOrder());
            }
            if (draft.getStereotype() != null) {
                relationAttrs.put("stereotype", draft.getStereotype());
            }
            String relationJsonData = JsonDataValidator.toJsonData(relationAttrs);
            JsonDataValidator.validate(relationJsonData);
            relation.setJsonData(relationJsonData);
            relation.setRawDataContextId(resolveRelationContext(rawDataRefId, draft.getContext()));
            relation.setBranchName(branch);
            relation.setCreatedAt(now);
            operationRelationVersionRepository.save(relation);
            operationRelationsSaved++;
        }

        SaveStats stats = new SaveStats();
        stats.setBatchId(batchId);
        stats.setProductsSaved(productVersionsByUid.size());
        stats.setContainersSaved(containerVersionsByUid.size());
        stats.setInterfacesSaved(interfaceVersionsByUid.size());
        stats.setOperationsSaved(operationVersionsByExtUid.size());
        stats.setBiStepsSaved(biStepVersionsByUid.size());
        stats.setE2eScenarioId(scenarioVersion.getE2eScenarioId());
        stats.setOperationRelationsSaved(operationRelationsSaved);
        return stats;
    }

    /**
     * Связь обязана иметь raw_data_context: cte_op_rel в ActualE2eScenarioRepository находит связи
     * артефакта только через raw_data_contexts, поэтому relation с NULL-контекстом молча выпадает
     * из публикации в fdm-products. Ветка free_text повторяет поведение ArtifactNoticeService для
     * остальных сущностей — у потока plantuml JSON-указателя на исходный текст нет.
     */
    private Long resolveRelationContext(Long rawDataRefId, String context) {
        return context != null && context.startsWith("/")
                ? rawDataContextService.pointTo(rawDataRefId, context)
                : rawDataContextService.pointToFreeText(rawDataRefId, context);
    }

    private ProductVersion resolveProductVersion(String productUid,
                                                  Map<String, ProductVersion> productVersionsInThisSnapshot) {
        if (productUid == null) return null;
        ProductVersion fromSnapshot = productVersionsInThisSnapshot.get(productUid);
        if (fromSnapshot != null) return fromSnapshot;

        ProductVersion existing = productRepository.findByUid(productUid)
                .flatMap(product -> productVersionRepository.findFirstByProductIdOrderByIdDesc(product.getId()))
                .orElse(null);
        if (existing == null) {
            log.warn("Container references productUid={} that is neither in this snapshot nor in the canonical "
                    + "catalog — container_versions.product_version_id stays NULL", productUid);
        }
        return existing;
    }

    private String resolveSourceCode(Long runId) {
        if (runId == null) return null;
        return pipelineRunRepository.findById(runId)
                .map(PipelineRun::getConfigurationId)
                .flatMap(configurationRepository::findById)
                .map(ru.beeline.staging.domain.Configuration::getSourceSystemId)
                .flatMap(sourceSystemId -> sourceSystemRepository.findById(sourceSystemId.intValue()))
                .map(ru.beeline.staging.domain.SourceSystem::getCode)
                .orElse(null);
    }

    @Data
    public static class SaveStats {
        private Long batchId;
        private int  productsSaved;
        private int  containersSaved;
        private int  interfacesSaved;
        private int  operationsSaved;
        private int  biStepsSaved;
        private Long e2eScenarioId;
        private int  operationRelationsSaved;
        private int  scenariosSaved;

        @Override
        public String toString() {
            return "batchId=" + batchId + " scenarios=" + scenariosSaved
                    + " products=" + productsSaved + " containers=" + containersSaved
                    + " biSteps=" + biStepsSaved + " e2eScenarioId=" + e2eScenarioId
                    + " ifaces=" + interfacesSaved + " ops=" + operationsSaved + " opRelations=" + operationRelationsSaved;
        }
    }
}
