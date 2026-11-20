/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.publisher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.client.ArchitectureProductsClient;
import ru.beeline.staging.client.ArchitectureProductsClient.FdmProductsClientException;
import ru.beeline.staging.client.ArchitectureProductsClient.RelationsPublishResult;
import ru.beeline.staging.client.CapabilityServiceClient;
import ru.beeline.staging.domain.BeeAtlasPublicationLog;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.RawDataRef;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.pipeline.transformer.StructurizrArchitectureSnapshot;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.RawDataRefRepository;
import ru.beeline.staging.service.ArtifactNoticeService;
import ru.beeline.staging.service.BeeAtlasPublicationLogService;
import ru.beeline.staging.service.RunBranchResolver;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * Публикует снимок прогона тремя вызовами: PUT /api/v1/product/{code}/relations в fdm-products,
 * PUT /api/v1/tech-capabilities в capability и POST /api/v1/product-tech-relation/{techId} в fdm-products.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StructurizrArchitecturePublisher implements ArtifactPublisher {

    public static final String MODULE_CODE = "structurizr-architecture-publisher";
    public static final String ARTIFACT_TYPE = "structurizr-architecture";

    static final String NOTICE_PUBLISH_PARTIAL = "publish.partial";
    static final String NOTICE_PUBLISH_FAILED = "publish.failed";

    private final RawDataRefRepository rawDataRefRepository;
    private final PipelineRunRepository pipelineRunRepository;
    private final RunBranchResolver runBranchResolver;
    private final ArchitectureProductsClient architectureProductsClient;
    private final CapabilityServiceClient capabilityServiceClient;
    private final ArtifactNoticeService artifactNoticeService;
    private final BeeAtlasPublicationLogService publicationLogService;
    private final ObjectMapper objectMapper;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() { return "Publishes the architecture snapshot to fdm-products (relations, tech relations) and capability (tech capabilities)"; }

    @Override
    public Map<String, Object> publish(String artifactUid, String artifactType, long rawDataRefId, Long runId)
            throws Exception {
        Integer createdByUserId = pipelineRunRepository.findById(runId)
                .map(PipelineRun::getCreatedByUserId)
                .orElse(null);
        return publishToBranch(rawDataRefId, runId, runBranchResolver.resolve(runId), null, createdByUserId)
                .summary();
    }

    /**
     * Общая публикация снимка в переданную ветку. После успеха трёх вызовов пишет строку журнала.
     */
    public ArchitecturePublishResult publishToBranch(
            long rawDataRefId,
            Long runId,
            String targetBranch,
            String sourceBranch,
            Integer createdByUserId) throws Exception {
        RawDataRef ref = rawDataRefRepository.findById(rawDataRefId)
                .orElseThrow(() -> new NoSuchElementException("RawDataRef not found: " + rawDataRefId));
        String snapshotJson = ref.getCanonicalSnapshotJson();
        if (snapshotJson == null || snapshotJson.isBlank()) {
            throw new IllegalStateException("No canonicalSnapshotJson present for rawDataRefId=" + rawDataRefId
                    + " — nothing to publish");
        }
        StructurizrArchitectureSnapshot snapshot =
                objectMapper.readValue(snapshotJson, StructurizrArchitectureSnapshot.class);
        String productCode = snapshot.getProduct().getUid();
        Long docId = docIdOf(runId);

        List<Map<String, Object>> relationsBody = relationsBodyOf(snapshot);
        RelationsPublishResult relationsResult;
        try {
            relationsResult = architectureProductsClient.putProductRelations(productCode, targetBranch, relationsBody);
        } catch (FdmProductsClientException e) {
            recordPublishFailed(productCode, rawDataRefId, runId, targetBranch, docId, e, Map.of("call", "relations"));
            throw e;
        }
        boolean partial = relationsResult.statusCode() == 207;
        if (partial) {
            recordPartial(productCode, rawDataRefId, runId, targetBranch, docId, relationsResult.body());
        }

        int capabilitiesPublished = 0;
        for (StructurizrArchitectureSnapshot.CapabilityDraft capability : snapshot.getCapabilities()) {
            String code = productCode + "." + capability.getCode();
            try {
                capabilityServiceClient.putTechCapability(techCapabilityBodyOf(capability, code, productCode));
                capabilitiesPublished++;
            } catch (Exception e) {
                recordPublishFailed(productCode, rawDataRefId, runId, targetBranch, docId, e,
                        Map.of("call", "tech-capability", "techCapabilityCode", code));
                throw e;
            }
        }

        int technologiesPublished = 0;
        for (StructurizrArchitectureSnapshot.TechnologyDraft technology : snapshot.getTechnologies()) {
            try {
                architectureProductsClient.postProductTechRelation(technology.getId(), productCode);
                technologiesPublished++;
            } catch (Exception e) {
                recordPublishFailed(productCode, rawDataRefId, runId, targetBranch, docId, e,
                        Map.of("call", "product-tech-relation", "techId", technology.getId()));
                throw e;
            }
        }

        LocalDateTime publishedAt = LocalDateTime.now();
        BeeAtlasPublicationLog journalEntry = writeJournal(
                runId, productCode, sourceBranch, targetBranch, createdByUserId, publishedAt, rawDataRefId);

        log.info("Published architecture uid={} branch={}: relationsStatus={} containers={} techCapabilities={} technologies={}",
                productCode, targetBranch, relationsResult.statusCode(), relationsBody.size(),
                capabilitiesPublished, technologiesPublished);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("published", true);
        summary.put("relationsStatus", relationsResult.statusCode());
        summary.put("containersPublished", relationsBody.size());
        summary.put("techCapabilitiesPublished", capabilitiesPublished);
        summary.put("technologiesPublished", technologiesPublished);
        if (partial) {
            summary.put("reason", "207 Multi-Status");
        }
        return new ArchitecturePublishResult(summary, journalEntry);
    }

    private BeeAtlasPublicationLog writeJournal(
            Long runId,
            String productCode,
            String sourceBranch,
            String targetBranch,
            Integer createdByUserId,
            LocalDateTime publishedAt,
            long rawDataRefId) {
        BeeAtlasPublicationLog entry = new BeeAtlasPublicationLog();
        entry.setPipelineRunId(runId);
        entry.setArtifactType(ARTIFACT_TYPE);
        entry.setArtifactUid(productCode);
        entry.setSourceBranch(blankToNull(sourceBranch));
        entry.setTargetBranch(targetBranch);
        entry.setCreatedByUserId(createdByUserId);
        entry.setPublishedAt(publishedAt);
        entry.setRawDataRefId(rawDataRefId);
        return publicationLogService.insert(entry);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    // ---------------------------------------------------------------- тело PUT relations

    private List<Map<String, Object>> relationsBodyOf(StructurizrArchitectureSnapshot snapshot) {
        List<Map<String, Object>> containers = new ArrayList<>();
        for (StructurizrArchitectureSnapshot.ContainerDraft container : snapshot.getContainers()) {
            Map<String, Object> containerBody = new LinkedHashMap<>();
            containerBody.put("code", processCode(container.getCode()));
            containerBody.put("name", orEmpty(container.getName()));
            containerBody.put("version", orEmpty(container.getVersion()));
            List<Map<String, Object>> interfaces = new ArrayList<>();
            for (StructurizrArchitectureSnapshot.InterfaceDraft iface : container.getInterfaces()) {
                interfaces.add(interfaceBodyOf(iface));
            }
            containerBody.put("interfaces", interfaces);
            containers.add(containerBody);
        }
        return containers;
    }

    private Map<String, Object> interfaceBodyOf(StructurizrArchitectureSnapshot.InterfaceDraft iface) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", processCode(iface.getCode()));
        body.put("name", orEmpty(iface.getName()));
        body.put("protocol", orEmpty(iface.getProtocol()));
        body.put("version", orEmpty(iface.getVersion()));
        body.put("specification", orEmpty(iface.getSpecification()));
        body.put("capabilityCode", orEmpty(iface.getCapabilityCode()));
        body.put("sla", slaOf(null, null, null));
        List<Map<String, Object>> methods = new ArrayList<>();
        for (StructurizrArchitectureSnapshot.MethodDraft method : iface.getMethods()) {
            Map<String, Object> methodBody = new LinkedHashMap<>();
            methodBody.put("name", orEmpty(method.getName()));
            methodBody.put("description", orEmpty(method.getDescription()));
            methodBody.put("capabilityCode", orEmpty(method.getCapabilityCode()));
            methodBody.put("parameters", List.of());
            methodBody.put("returnType", "");
            methodBody.put("type", "");
            methodBody.put("sla", slaOf(method.getRps(), method.getLatency(), method.getErrorRate()));
            methods.add(methodBody);
        }
        body.put("methods", methods);
        return body;
    }

    /** Код в теле укорачивается как process_code: сегмент до первой точки, иначе строка целиком. */
    static String processCode(String code) {
        if (code == null) {
            return "";
        }
        int dot = code.indexOf('.');
        return dot < 0 ? code : code.substring(0, dot);
    }

    private static Map<String, Object> slaOf(Double rps, Double latency, Double errorRate) {
        Map<String, Object> sla = new LinkedHashMap<>();
        sla.put("rps", rps);
        sla.put("latency", latency);
        sla.put("error_rate", errorRate);
        return sla;
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    // ---------------------------------------------------------------- тело PUT tech-capabilities

    private Map<String, Object> techCapabilityBodyOf(StructurizrArchitectureSnapshot.CapabilityDraft capability,
            String code, String productCode) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", capability.getName());
        body.put("description", capability.getDescription());
        body.put("author", capability.getAuthor());
        body.put("owner", capability.getOwner());
        body.put("status", capability.getStatus());
        body.put("parents", capability.getParents());
        body.put("targetSystemCode", productCode);
        return body;
    }

    // ---------------------------------------------------------------- notices

    private void recordPartial(String artifactUid, long rawDataRefId, Long runId, String branch, Long docId,
            JsonNode responseBody) {
        Map<String, Object> details = baseDetails(artifactUid, branch, docId, runId);
        details.put("status", 207);
        details.put("errorEntity", responseBody == null ? null : responseBody.path("errorEntity"));
        saveNotice(NOTICE_PUBLISH_PARTIAL, "warning", artifactUid, rawDataRefId,
                "fdm-products принял запрос и вернул errorEntity (207)", details);
    }

    private void recordPublishFailed(String artifactUid, long rawDataRefId, Long runId, String branch, Long docId,
            Exception e, Map<String, Object> callDetails) {
        log.error("Architecture publish failed for uid={}, runId={}: {}", artifactUid, runId, e.getMessage());
        Map<String, Object> details = baseDetails(artifactUid, branch, docId, runId);
        if (e instanceof FdmProductsClientException clientError) {
            details.put("status", clientError.getStatusCode());
            details.put("responseBody", clientError.getResponseBody());
        } else {
            details.put("error", e.getMessage());
        }
        details.putAll(callDetails);
        saveNotice(NOTICE_PUBLISH_FAILED, "error", artifactUid, rawDataRefId, "Ошибка публикации архитектуры", details);
    }

    private Map<String, Object> baseDetails(String artifactUid, String branch, Long docId, Long runId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("uid", artifactUid);
        details.put("branch", branch);
        details.put("docId", docId);
        details.put("pipelineRunId", runId);
        return details;
    }

    private Long docIdOf(Long runId) {
        try {
            String payload = pipelineRunRepository.findById(runId).map(PipelineRun::getPayload).orElse(null);
            if (payload == null) {
                return null;
            }
            JsonNode docId = objectMapper.readTree(payload).path("docId");
            return docId.canConvertToLong() ? docId.asLong() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void saveNotice(String code, String level, String artifactUid, long rawDataRefId, String message,
            Map<String, Object> details) {
        String detailsJson;
        try {
            detailsJson = objectMapper.writeValueAsString(details);
        } catch (Exception jsonError) {
            detailsJson = "{}";
        }
        ArtifactNotice notice = new ArtifactNotice(null, null, code, level, "publish",
                rawDataRefId, "product", artifactUid, null, message, detailsJson, null, null, artifactUid, null);
        artifactNoticeService.saveNoticeInNewTransaction(rawDataRefId, notice);
    }

    public record ArchitecturePublishResult(Map<String, Object> summary, BeeAtlasPublicationLog journalEntry) {}
}
