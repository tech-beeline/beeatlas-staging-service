/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.manual;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.RawDataRef;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.RawDataRefRepository;

/**
 * SFDM-4267: после saver прогон structurizr-architecture встаёт на паузу, как e2e-plantuml: apply продолжает
 * publisher, decline завершает прогон без публикации, правок нет.
 *
 * <p>Контекст паузы собирается в момент чтения из canonical_snapshot_json прогона, draft_json не используется.
 * Дерево: контейнер с technologies и interfaces, интерфейс с capability и methods, метод с capability и sla.
 * Карточка технической возможности стоит только на узле, чей capabilityCode на неё указывает.
 */
@Slf4j
@Component
public class StructurizrArchitectureManualOperations extends ApplyOrDeclineManualOperations {

    public static final String ARTIFACT_TYPE = "structurizr-architecture";

    private final PipelineRunRepository pipelineRunRepository;
    private final RawDataRefRepository  rawDataRefRepository;
    private final ObjectMapper          objectMapper;

    public StructurizrArchitectureManualOperations(PipelineRunRepository pipelineRunRepository,
                                                   RawDataRefRepository rawDataRefRepository,
                                                   ObjectMapper objectMapper) {
        super(pipelineRunRepository, objectMapper);
        this.pipelineRunRepository = pipelineRunRepository;
        this.rawDataRefRepository = rawDataRefRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    public String artifactType() {
        return ARTIFACT_TYPE;
    }

    @Override
    public JsonNode pauseContext(Long runId) {
        PipelineRun run = pipelineRunRepository.findById(runId).orElse(null);
        if (run == null) {
            return null;
        }
        JsonNode snapshot = snapshotOf(run);
        if (snapshot == null) {
            return null;
        }

        String alias = run.getArtifactUid();
        ObjectNode result = objectMapper.createObjectNode();
        result.put("alias", alias);
        result.put("branch", run.getBranch());
        Long docId = docIdOf(run);
        if (docId == null) {
            result.putNull("docId");
        } else {
            result.put("docId", docId);
        }
        result.set("product", productOf(snapshot.path("product")));

        JsonNode capabilities = snapshot.path("capabilities");
        String prefix = alias == null ? null : alias.strip() + ".";
        ArrayNode containers = result.putArray("containers");
        for (JsonNode container : snapshot.path("containers")) {
            containers.add(containerOf(container, capabilities, prefix));
        }
        return result;
    }

    private JsonNode snapshotOf(PipelineRun run) {
        Long rawDataRefId = run.getRawDataRefId();
        String snapshotJson = rawDataRefId == null ? null : rawDataRefRepository.findById(rawDataRefId)
                .map(RawDataRef::getCanonicalSnapshotJson)
                .orElse(null);
        if (snapshotJson == null || snapshotJson.isBlank()) {
            log.warn("У запуска {} нет канонического снимка архитектуры (rawDataRefId={}) — контекст паузы пуст",
                    run.getId(), rawDataRefId);
            return null;
        }
        try {
            JsonNode snapshot = objectMapper.readTree(snapshotJson);
            if (snapshot == null || !snapshot.isObject()) {
                log.warn("Канонический снимок запуска {} не является JSON-объектом — контекст паузы пуст", run.getId());
                return null;
            }
            return snapshot;
        } catch (Exception e) {
            log.warn("Канонический снимок запуска {} не читается как JSON — контекст паузы пуст", run.getId(), e);
            return null;
        }
    }

    private Long docIdOf(PipelineRun run) {
        String payload = run.getPayload();
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            JsonNode docId = objectMapper.readTree(payload).path("docId");
            return docId.canConvertToLong() ? docId.asLong() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private ObjectNode productOf(JsonNode product) {
        ObjectNode node = objectMapper.createObjectNode();
        copyText(node, product, "name");
        copyText(node, product, "description");
        copyText(node, product, "version");
        copyText(node, product, "author");
        return node;
    }

    private ObjectNode containerOf(JsonNode container, JsonNode capabilities, String prefix) {
        ObjectNode node = objectMapper.createObjectNode();
        copyText(node, container, "code");
        copyText(node, container, "name");
        copyText(node, container, "description");
        copyText(node, container, "version");
        ArrayNode technologies = node.putArray("technologies");
        for (JsonNode technology : container.path("technologies")) {
            ObjectNode tech = technologies.addObject();
            copyNumber(tech, "id", technology.path("id"));
            copyText(tech, technology, "label");
        }
        ArrayNode interfaces = node.putArray("interfaces");
        for (JsonNode iface : container.path("interfaces")) {
            interfaces.add(interfaceOf(iface, capabilities, prefix));
        }
        return node;
    }

    private ObjectNode interfaceOf(JsonNode iface, JsonNode capabilities, String prefix) {
        ObjectNode node = objectMapper.createObjectNode();
        copyText(node, iface, "code");
        copyText(node, iface, "name");
        copyText(node, iface, "description");
        copyText(node, iface, "version");
        copyText(node, iface, "protocol");
        copyText(node, iface, "specification");
        node.set("capability", capabilityOf(textOrNull(iface, "capabilityCode"), capabilities, prefix));
        ArrayNode methods = node.putArray("methods");
        for (JsonNode method : iface.path("methods")) {
            methods.add(methodOf(method, capabilities, prefix));
        }
        return node;
    }

    private ObjectNode methodOf(JsonNode method, JsonNode capabilities, String prefix) {
        ObjectNode node = objectMapper.createObjectNode();
        copyText(node, method, "name");
        copyText(node, method, "description");
        node.set("capability", capabilityOf(textOrNull(method, "capabilityCode"), capabilities, prefix));
        ObjectNode sla = node.putObject("sla");
        copyNumber(sla, "rps", method.path("rps"));
        copyNumber(sla, "latency", method.path("latency"));
        copyNumber(sla, "errorRate", method.path("errorRate"));
        return node;
    }

    /**
     * Карточка ТС узла: первая запись capabilities[] снимка, чей code равен capabilityCode либо
     * {alias}.{code} равен capabilityCode. code в карточке — capabilityCode узла как есть.
     * Карточки нет — заполнен только code, parents = [].
     */
    private JsonNode capabilityOf(String capabilityCode, JsonNode capabilities, String prefix) {
        if (capabilityCode == null || capabilityCode.isBlank()) {
            return objectMapper.nullNode();
        }
        JsonNode card = objectMapper.missingNode();
        for (JsonNode candidate : capabilities) {
            String code = textOrNull(candidate, "code");
            if (code != null && (capabilityCode.equals(code)
                    || (prefix != null && capabilityCode.equals(prefix + code)))) {
                card = candidate;
                break;
            }
        }
        ObjectNode node = objectMapper.createObjectNode();
        node.put("code", capabilityCode);
        copyText(node, card, "name");
        copyText(node, card, "description");
        copyText(node, card, "author");
        copyText(node, card, "owner");
        copyText(node, card, "status");
        ArrayNode parents = node.putArray("parents");
        for (JsonNode parent : card.path("parents")) {
            if (!parent.isNull()) {
                parents.add(parent.asText());
            }
        }
        copyText(node, card, "version");
        copyText(node, card, "goalFrom");
        copyText(node, card, "goalTo");
        copyText(node, card, "extUid");
        return node;
    }

    private static void copyText(ObjectNode target, JsonNode source, String field) {
        target.put(field, textOrNull(source, field));
    }

    private static void copyNumber(ObjectNode target, String field, JsonNode value) {
        if (value != null && value.isNumber()) {
            target.set(field, value);
        } else {
            target.putNull(field);
        }
    }

    private static String textOrNull(JsonNode source, String field) {
        JsonNode value = source == null ? null : source.get(field);
        return value == null || value.isNull() || value.isMissingNode() ? null : value.asText();
    }
}
