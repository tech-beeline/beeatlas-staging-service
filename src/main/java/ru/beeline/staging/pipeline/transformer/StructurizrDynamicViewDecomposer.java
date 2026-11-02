/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.transformer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.client.ProductServiceClient;
import ru.beeline.staging.dto.e2e.StructurizrSequencePauseContext;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.e2e.OperationCall;
import ru.beeline.staging.pipeline.structurizr.StructurizrParsingUtils;
import ru.beeline.staging.product.dto.search.MatchedArchOperation;
import ru.beeline.staging.product.dto.search.OperationMatchCandidate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static ru.beeline.staging.pipeline.structurizr.StructurizrParsingUtils.firstNonBlank;
import static ru.beeline.staging.pipeline.structurizr.StructurizrParsingUtils.parseSlaProperties;
import static ru.beeline.staging.pipeline.structurizr.StructurizrParsingUtils.textOrNull;

/**
 * SFDM-4236: разбирает dynamic view целевой системы workspace Structurizr в модель e2e —
 * по одному E2ESequenceSnapshot на диаграмму, как у Sparx и PlantUML.
 *
 * <p>Каждый метод диаграммы сопоставляется с product.operation тем же поиском, что у use-case и e2e-plantuml
 * (POST /api/v1/operation/search-matched), одним вызовом на весь набор кандидатов. Ровно одна найденная
 * операция — её id в connectionOperationId; notFound, пустой ответ или больше одной строки — null.
 * Недоступный поиск — ошибка transformer, снимок не пишется.</p>
 *
 * <p>SFDM-4268: контекст паузы — все sequence прогона и дерево вызовов каждой, собранное тем же проходом,
 * что пишет operation_relations. В узле — match с результатом того же поиска: matched, not_found или skipped.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StructurizrDynamicViewDecomposer {

    public static final String EXCLUDE = "structurizr_sequence.transform.exclude";
    public static final String SEARCH_UNAVAILABLE = "structurizr_sequence.transform.search_matched_unavailable";
    public static final String AMBIGUOUS_MATCH = "structurizr_sequence.transform.operation_match_ambiguous";
    public static final String NOT_IN_LANDSCAPE = "structurizr_sequence.transform.operation_not_in_landscape";
    public static final String UNKNOWN_REQUEST = "structurizr_sequence.transform.unknown_request";
    public static final String NO_SCENARIOS = "structurizr_sequence.transform.no_scenarios";
    public static final String VIEW_SKIPPED = "structurizr_sequence.transform.dynamic_view_skipped";

    private static final String UNKNOWN_TYPE = OperationCall.UNKNOWN_TYPE;
    private static final String DEFAULT_PROTOCOL = "UNKNOWN";

    private final ProductServiceClient productServiceClient;
    private final ObjectMapper         objectMapper;

    /**
     * @param snapshot     снимки диаграмм или null, если снимок писать нельзя (есть ошибка)
     * @param pauseContext контекст паузы или null вместе со снимком
     */
    public record Result(StructurizrE2eSnapshot snapshot, List<ArtifactNotice> notices,
                         StructurizrSequencePauseContext pauseContext) {
    }

    enum Kind { PERSON, SYSTEM, CONTAINER, COMPONENT }

    record Element(String id, Kind kind, String productCode, String productName,
                   String containerUid, String containerName, String pointer) {
    }

    record ApiOperation(String interfaceCode, String interfaceName, String protocol, String containerUid,
                        String containerName, Double rps, Double latency, Double errorRate, String pointer) {
    }

    private record Relationship(String sourceId, String destinationId, String description) {
    }

    private record View(int index, String key, String name, String description, JsonNode node) {

        String pointer() {
            return "/views/dynamicViews/" + index;
        }
    }

    private record Call(View view, int relationshipIndex, String callerId, String receiverId, Element receiver,
                        String type, String name, String label) {

        String pointer() {
            return view.pointer() + "/relationships/" + relationshipIndex;
        }

        boolean unknown() {
            return UNKNOWN_TYPE.equals(type);
        }
    }

    private record Match(Integer operationId, Integer interfaceId, Map<String, Object> attributes,
                         StructurizrSequencePauseContext.Match view) {
    }

    public Result decompose(JsonNode root, String artifactUid, Long docId) {
        return decompose(root, artifactUid, null, docId);
    }

    public Result decompose(JsonNode root, String artifactUid, String branch, Long docId) {
        List<ArtifactNotice> notices = new ArrayList<>();

        String cmdb = StructurizrParsingUtils.workspaceCmdb(root);
        StructurizrParsingUtils.IndexedNode target = cmdb == null ? null
                : StructurizrParsingUtils.targetSoftwareSystemEntry(root, cmdb);
        if (target == null) {
            notices.add(notice(NO_SCENARIOS, "error", Map.of("artifactUid", artifactUid,
                    "reason", "В workspace нет целевой системы " + cmdb)));
            return new Result(null, notices, null);
        }
        String targetSystemId = textOrNull(target.node(), "id");

        Map<String, Element> elements = indexElements(root.path("model"), cmdb, targetSystemId);
        Map<String, ApiOperation> apiByContainerKey = new HashMap<>();
        Map<String, List<ApiOperation>> apiByProductKey = new HashMap<>();
        indexApiOperations(root.path("model"), elements, apiByContainerKey, apiByProductKey);
        Map<String, Relationship> relationships = indexRelationships(root.path("model"));

        List<View> views = targetViews(root, targetSystemId, notices);
        Map<View, List<Call>> callsByView = new LinkedHashMap<>();
        for (View view : views) {
            callsByView.put(view, collectCalls(view, relationships, elements, notices));
        }

        Map<String, Match> matchByKey;
        try {
            matchByKey = searchMatches(callsByView, notices);
        } catch (RuntimeException e) {
            notices.add(notice(SEARCH_UNAVAILABLE, "error", Map.of("artifactUid", artifactUid,
                    "reason", String.valueOf(e.getMessage()))));
            return new Result(null, notices, null);
        }

        StructurizrE2eSnapshot snapshot = new StructurizrE2eSnapshot();
        List<StructurizrSequencePauseContext.Sequence> sequences = new ArrayList<>();
        for (Map.Entry<View, List<Call>> entry : callsByView.entrySet()) {
            View view = entry.getKey();
            List<StructurizrSequencePauseContext.Call> roots = new ArrayList<>();
            snapshot.getScenarios().add(buildScenario(view, entry.getValue(), apiByContainerKey, apiByProductKey,
                    matchByKey, roots, notices));
            String description = view.description() == null || view.description().isBlank()
                    ? null : view.description();
            sequences.add(new StructurizrSequencePauseContext.Sequence(view.key(), view.name(), description, roots));
        }

        if (snapshot.getScenarios().isEmpty()) {
            notices.add(notice(NO_SCENARIOS, "error", Map.of("artifactUid", artifactUid,
                    "reason", "Нет ни одной dynamic view системы " + cmdb + " с ключом")));
            return new Result(null, notices, null);
        }
        return new Result(snapshot, notices,
                new StructurizrSequencePauseContext(artifactUid, branch, docId, sequences));
    }

    // ---------------------------------------------------------------- model indexes

    private Map<String, Element> indexElements(JsonNode model, String cmdb, String targetSystemId) {
        Map<String, Element> elements = new HashMap<>();
        int personIdx = 0;
        for (JsonNode person : model.path("people")) {
            String id = textOrNull(person, "id");
            if (id != null) {
                elements.put(id, new Element(id, Kind.PERSON, null, textOrNull(person, "name"), null, null,
                        "/model/people/" + personIdx));
            }
            personIdx++;
        }
        int systemIdx = 0;
        for (JsonNode system : model.path("softwareSystems")) {
            String systemPointer = "/model/softwareSystems/" + systemIdx;
            systemIdx++;
            String systemId = textOrNull(system, "id");
            String productCode = systemId != null && systemId.equals(targetSystemId) ? cmdb : productCodeOf(system);
            String productName = firstNonBlank(textOrNull(system, "name"), productCode);
            if (systemId != null) {
                elements.put(systemId, new Element(systemId, Kind.SYSTEM, productCode, productName, null, null,
                        systemPointer));
            }
            int containerIdx = 0;
            for (JsonNode container : system.path("containers")) {
                String containerPointer = systemPointer + "/containers/" + containerIdx;
                containerIdx++;
                String containerId = textOrNull(container, "id");
                String containerName = textOrNull(container, "name");
                String containerUid = firstNonBlank(textOrNull(container.path("properties"), "external_name"),
                        containerName, containerId);
                if (containerId != null) {
                    elements.put(containerId, new Element(containerId, Kind.CONTAINER, productCode, productName,
                            containerUid, firstNonBlank(containerName, containerUid), containerPointer));
                }
                int componentIdx = 0;
                for (JsonNode component : container.path("components")) {
                    String componentId = textOrNull(component, "id");
                    if (componentId != null) {
                        elements.put(componentId, new Element(componentId, Kind.COMPONENT, productCode, productName,
                                containerUid, firstNonBlank(containerName, containerUid),
                                containerPointer + "/components/" + componentIdx));
                    }
                    componentIdx++;
                }
            }
        }
        return elements;
    }

    private static String productCodeOf(JsonNode system) {
        JsonNode properties = system.path("properties");
        String code = firstNonBlank(textOrNull(properties, "cmdb"), textOrNull(properties, "structurizr.dsl.identifier"));
        return code == null ? null : code.trim();
    }

    private void indexApiOperations(JsonNode model, Map<String, Element> elements,
                                    Map<String, ApiOperation> apiByContainerKey,
                                    Map<String, List<ApiOperation>> apiByProductKey) {
        for (JsonNode system : model.path("softwareSystems")) {
            for (JsonNode container : system.path("containers")) {
                Element containerElement = elements.get(textOrNull(container, "id"));
                if (containerElement == null || containerElement.productCode() == null) {
                    continue;
                }
                for (JsonNode component : container.path("components")) {
                    if (!"api".equals(textOrNull(component, "type"))) {
                        continue;
                    }
                    Element componentElement = elements.get(textOrNull(component, "id"));
                    JsonNode properties = component.path("properties");
                    String interfaceCode = textOrNull(properties, "external_name");
                    if (interfaceCode == null || interfaceCode.isBlank()) {
                        continue;
                    }
                    String protocol = firstNonBlank(textOrNull(properties, "protocol"), "REST");
                    String interfaceName = firstNonBlank(textOrNull(component, "name"), interfaceCode);
                    Iterator<Map.Entry<String, JsonNode>> fields = properties.fields();
                    while (fields.hasNext()) {
                        Map.Entry<String, JsonNode> field = fields.next();
                        if (StructurizrParsingUtils.RESERVED_INTERFACE_PROPERTY_KEYS
                                .contains(field.getKey().toLowerCase(Locale.ROOT))) {
                            continue;
                        }
                        OperationCall call = OperationCall.parse(field.getKey());
                        if (call.unknown()) {
                            continue;
                        }
                        Map<String, String> sla = parseSlaProperties(field.getValue().isTextual()
                                ? field.getValue().asText() : null);
                        ApiOperation api = new ApiOperation(interfaceCode.trim(), interfaceName, protocol,
                                containerElement.containerUid(), containerElement.containerName(),
                                number(sla.get("RPS")), number(sla.get("LATENCY")), number(sla.get("ERROR_RATE")),
                                componentElement != null ? componentElement.pointer() : containerElement.pointer());
                        String operationKey = operationKey(call.type(), call.name());
                        apiByContainerKey.putIfAbsent(containerElement.containerUid() + "|" + operationKey, api);
                        apiByProductKey.computeIfAbsent(lower(containerElement.productCode()) + "|" + operationKey,
                                k -> new ArrayList<>()).add(api);
                    }
                }
            }
        }
    }

    private Map<String, Relationship> indexRelationships(JsonNode model) {
        Map<String, Relationship> byId = new HashMap<>();
        for (JsonNode person : model.path("people")) {
            indexRelationshipsOf(person, byId);
        }
        for (JsonNode system : model.path("softwareSystems")) {
            indexRelationshipsOf(system, byId);
            for (JsonNode container : system.path("containers")) {
                indexRelationshipsOf(container, byId);
                for (JsonNode component : container.path("components")) {
                    indexRelationshipsOf(component, byId);
                }
            }
        }
        for (JsonNode deploymentNode : model.path("deploymentNodes")) {
            indexDeploymentNode(deploymentNode, byId);
        }
        return byId;
    }

    private void indexDeploymentNode(JsonNode node, Map<String, Relationship> byId) {
        indexRelationshipsOf(node, byId);
        for (JsonNode child : node.path("children")) {
            indexDeploymentNode(child, byId);
        }
        for (JsonNode instance : node.path("containerInstances")) {
            indexRelationshipsOf(instance, byId);
        }
        for (JsonNode instance : node.path("softwareSystemInstances")) {
            indexRelationshipsOf(instance, byId);
        }
    }

    private static void indexRelationshipsOf(JsonNode element, Map<String, Relationship> byId) {
        for (JsonNode relationship : element.path("relationships")) {
            String id = textOrNull(relationship, "id");
            if (id != null) {
                byId.put(id, new Relationship(textOrNull(relationship, "sourceId"),
                        textOrNull(relationship, "destinationId"), textOrNull(relationship, "description")));
            }
        }
    }

    // ---------------------------------------------------------------- dynamic views and calls

    private List<View> targetViews(JsonNode root, String targetSystemId, List<ArtifactNotice> notices) {
        List<View> views = new ArrayList<>();
        java.util.Set<String> seenKeys = new java.util.HashSet<>();
        int index = 0;
        for (JsonNode node : root.path("views").path("dynamicViews")) {
            int viewIndex = index++;
            if (targetSystemId == null || !targetSystemId.equals(textOrNull(node, "elementId"))) {
                continue;
            }
            String key = textOrNull(node, "key");
            if (key == null || key.isBlank()) {
                notices.add(notice(VIEW_SKIPPED, "warning", Map.of("pointer", "/views/dynamicViews/" + viewIndex,
                        "reason", "У dynamic view нет key — сценарий не создаётся")));
                continue;
            }
            if (!seenKeys.add(key.trim().toLowerCase(Locale.ROOT))) {
                notices.add(notice(VIEW_SKIPPED, "warning", Map.of("pointer", "/views/dynamicViews/" + viewIndex,
                        "reason", "Повтор key " + key.trim() + " — сценарий берётся из первой dynamic view")));
                continue;
            }
            String description = textOrNull(node, "description");
            String name = firstNonBlank(description, key);
            views.add(new View(viewIndex, key.trim(), name, description, node));
        }
        return views;
    }

    private List<Call> collectCalls(View view, Map<String, Relationship> relationships, Map<String, Element> elements,
                                    List<ArtifactNotice> notices) {
        record Step(int index, int order, JsonNode node) {
        }
        List<Step> steps = new ArrayList<>();
        int index = 0;
        for (JsonNode step : view.node().path("relationships")) {
            steps.add(new Step(index, orderOf(step), step));
            index++;
        }
        steps.sort(Comparator.comparingInt(Step::order).thenComparingInt(Step::index));

        List<Call> calls = new ArrayList<>();
        for (Step step : steps) {
            String pointer = view.pointer() + "/relationships/" + step.index();
            if (step.node().path("response").asBoolean(false)) {
                continue;
            }
            Relationship relationship = relationships.get(textOrNull(step.node(), "id"));
            if (relationship == null) {
                notices.add(excluded(view, pointer, "relationship_not_in_model"));
                continue;
            }
            String label = firstNonBlank(textOrNull(step.node(), "description"), relationship.description());
            OperationCall operationCall = OperationCall.parse(label);
            if (operationCall.unknown()) {
                notices.add(notice(UNKNOWN_REQUEST, "info", Map.of("diagram", view.key(), "pointer", pointer,
                        "path", operationCall.name())));
            }
            Element receiver = elements.get(relationship.destinationId());
            if (receiver == null || receiver.productCode() == null || receiver.productCode().isBlank()) {
                notices.add(excluded(view, pointer, receiver == null ? "receiver_not_in_model"
                        : receiver.kind() == Kind.PERSON ? "receiver_is_not_a_product" : "receiver_without_cmdb"));
                receiver = null;
            }
            calls.add(new Call(view, step.index(), relationship.sourceId(), relationship.destinationId(), receiver,
                    operationCall.type(), operationCall.name(), label));
        }
        return calls;
    }

    private static int orderOf(JsonNode step) {
        JsonNode order = step.path("order");
        if (order.isMissingNode() || order.isNull()) {
            return Integer.MAX_VALUE;
        }
        if (order.isNumber()) {
            return order.asInt();
        }
        try {
            return Integer.parseInt(order.asText().trim());
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    // ---------------------------------------------------------------- operation search

    private Map<String, Match> searchMatches(Map<View, List<Call>> callsByView, List<ArtifactNotice> notices) {
        Map<String, OperationMatchCandidate> candidates = new LinkedHashMap<>();
        for (List<Call> calls : callsByView.values()) {
            for (Call call : calls) {
                if (call.receiver() == null || call.unknown()) {
                    continue;
                }
                candidates.putIfAbsent(matchKey(call.receiver().productCode(), call.name(), call.type()),
                        new OperationMatchCandidate(call.name(), call.type(), null, call.receiver().productCode()));
            }
        }
        if (candidates.isEmpty()) {
            return Map.of();
        }

        Map<String, List<MatchedArchOperation>> found = new HashMap<>();
        for (MatchedArchOperation match : productServiceClient.searchMatchedOperations(
                new ArrayList<>(candidates.values()))) {
            if (match == null || Boolean.TRUE.equals(match.getNotFound()) || match.getId() == null) {
                continue;
            }
            String requested = match.getRequestedMethodName() != null ? match.getRequestedMethodName() : match.getName();
            found.computeIfAbsent(matchKey(match.getProductCode(), requested, match.getType()), k -> new ArrayList<>())
                    .add(match);
        }

        Map<String, Match> matchByKey = new HashMap<>();
        for (Map.Entry<String, OperationMatchCandidate> candidate : candidates.entrySet()) {
            List<MatchedArchOperation> rows = found.getOrDefault(candidate.getKey(), List.of());
            if (rows.size() == 1) {
                MatchedArchOperation match = rows.get(0);
                matchByKey.put(candidate.getKey(), new Match(match.getId(),
                        match.getInterfaceObj() != null ? match.getInterfaceObj().getId() : null,
                        matchedAttributes(match), matchedView(match)));
            } else if (rows.size() > 1) {
                notices.add(notice(AMBIGUOUS_MATCH, "warning", Map.of(
                        "productCode", candidate.getValue().getProductCode(),
                        "method", candidate.getValue().getMethodType() + " " + candidate.getValue().getMethodName(),
                        "matches", rows.size())));
            }
        }
        return matchByKey;
    }

    private static Map<String, Object> matchedAttributes(MatchedArchOperation match) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("operationId", match.getId());
        attributes.put("name", match.getName());
        attributes.put("type", match.getType());
        if (match.getInterfaceObj() != null) {
            attributes.put("interfaceCode", match.getInterfaceObj().getCode());
            attributes.put("interfaceName", match.getInterfaceObj().getName());
        }
        if (match.getContainer() != null) {
            attributes.put("containerCode", match.getContainer().getCode());
            attributes.put("containerName", match.getContainer().getName());
        }
        if (match.getProduct() != null) {
            attributes.put("productAlias", match.getProduct().getAlias());
            attributes.put("productName", match.getProduct().getName());
        }
        attributes.values().removeIf(java.util.Objects::isNull);
        return attributes;
    }

    private static StructurizrSequencePauseContext.Match matchedView(MatchedArchOperation match) {
        return new StructurizrSequencePauseContext.Match(StructurizrSequencePauseContext.MATCHED, match.getId(),
                match.getName(), match.getType(),
                match.getInterfaceObj() != null ? match.getInterfaceObj().getCode() : null,
                match.getInterfaceObj() != null ? match.getInterfaceObj().getName() : null,
                match.getContainer() != null ? match.getContainer().getCode() : null,
                match.getContainer() != null ? match.getContainer().getName() : null,
                match.getProduct() != null ? match.getProduct().getAlias() : null,
                match.getProduct() != null ? match.getProduct().getName() : null);
    }

    /** match узла: тип UNKNOWN в поиск не входил — skipped; ровно одна строка поиска — matched; иначе not_found. */
    private static StructurizrSequencePauseContext.Match matchOf(Call call, Match match) {
        if (call.unknown()) {
            return StructurizrSequencePauseContext.Match.of(StructurizrSequencePauseContext.SKIPPED);
        }
        return match != null ? match.view()
                : StructurizrSequencePauseContext.Match.of(StructurizrSequencePauseContext.NOT_FOUND);
    }

    // ---------------------------------------------------------------- snapshot of one diagram

    private E2ESequenceSnapshot buildScenario(View view, List<Call> calls,
                                              Map<String, ApiOperation> apiByContainerKey,
                                              Map<String, List<ApiOperation>> apiByProductKey,
                                              Map<String, Match> matchByKey,
                                              List<StructurizrSequencePauseContext.Call> roots,
                                              List<ArtifactNotice> notices) {
        E2ESequenceSnapshot snapshot = new E2ESequenceSnapshot();
        E2ESequenceSnapshot.E2eScenarioDraft scenario = new E2ESequenceSnapshot.E2eScenarioDraft();
        scenario.setUid(view.key());
        scenario.setExtUid(view.key());
        scenario.setName(view.name());
        scenario.setDescription(view.description());
        scenario.setContext(view.pointer());
        snapshot.setE2eScenario(scenario);

        Map<String, E2ESequenceSnapshot.ProductDraft> products = new LinkedHashMap<>();
        Map<String, E2ESequenceSnapshot.ContainerDraft> containers = new LinkedHashMap<>();
        Map<String, E2ESequenceSnapshot.InterfaceDraft> interfaces = new LinkedHashMap<>();
        Map<String, E2ESequenceSnapshot.OperationDraft> operations = new LinkedHashMap<>();
        Map<String, String> activeOperationByElement = new HashMap<>();
        Map<String, StructurizrSequencePauseContext.Call> activeNodeByElement = new HashMap<>();
        Map<String, String> excludedParentByElement = new HashMap<>();
        Map<String, Integer> callOrderByCaller = new HashMap<>();

        for (Call call : calls) {
            Element receiver = call.receiver();
            if (receiver == null) {
                markExcluded(call, null, activeOperationByElement, activeNodeByElement, excludedParentByElement);
                continue;
            }
            String excludedParent = excludedParentByElement.get(call.callerId());
            if (excludedParent != null) {
                notices.add(notice(EXCLUDE, "warning", Map.of("diagram", view.key(), "pointer", call.pointer(),
                        "reason", "parent_excluded", "parentPointer", excludedParent)));
                markExcluded(call, excludedParent, activeOperationByElement, activeNodeByElement,
                        excludedParentByElement);
                continue;
            }

            String productUid = receiver.productCode();
            ApiOperation api = resolveApi(call, apiByContainerKey, apiByProductKey);
            String containerUid = api != null ? api.containerUid()
                    : receiver.containerUid() != null ? receiver.containerUid() : productUid;
            String containerName = api != null ? api.containerName()
                    : receiver.containerName() != null ? receiver.containerName() : productUid;
            String interfaceCode = api != null ? api.interfaceCode()
                    : PlantUmlE2eDecomposer.interfaceCode(call.type(), call.name());
            String interfaceUid = interfaceCode + "." + containerUid;
            String operationUid = PlantUmlE2eDecomposer.operationUid(productUid, interfaceCode, call.type(), call.name());
            Match match = call.unknown() ? null : matchByKey.get(matchKey(productUid, call.name(), call.type()));

            products.computeIfAbsent(productUid, uid -> product(uid, receiver));
            containers.computeIfAbsent(containerUid, uid -> container(uid, containerName, productUid, receiver));
            interfaces.computeIfAbsent(interfaceUid, uid -> anInterface(uid, interfaceCode, containerUid, call, api));
            boolean newOperation = !operations.containsKey(operationUid);
            operations.computeIfAbsent(operationUid, uid -> operation(uid, interfaceUid, call, api, match));
            if (newOperation) {
                if (match == null && !call.unknown()) {
                    notices.add(notice(NOT_IN_LANDSCAPE, "warning", Map.of("diagram", view.key(),
                            "pointer", call.pointer(), "productCode", productUid, "method", call.type(),
                            "path", call.name())));
                }
            }

            String callerOperation = activeOperationByElement.get(call.callerId());
            String callerKey = callerOperation == null ? "" : callerOperation;
            int callOrder = callOrderByCaller.merge(callerKey, 1, Integer::sum) - 1;

            E2ESequenceSnapshot.OperationRelationDraft relation = new E2ESequenceSnapshot.OperationRelationDraft();
            relation.setCallerOperationExtUid(callerOperation);
            relation.setCalleeOperationExtUid(operationUid);
            relation.setCallOrder(callOrder);
            relation.setContext(call.pointer());
            snapshot.getOperationRelations().add(relation);

            // узел дерева паузы: ребёнок того узла, который сейчас активная операция вызывающего.
            // order считается среди детей этого узла: при повторе метода callOrder связи продолжает
            // нумерацию по операции, а у второго узла дети нумеруются заново с нуля
            StructurizrSequencePauseContext.Call parent = activeNodeByElement.get(call.callerId());
            List<StructurizrSequencePauseContext.Call> siblings = parent == null ? roots : parent.calls();
            StructurizrSequencePauseContext.Call node = new StructurizrSequencePauseContext.Call(siblings.size(),
                    call.type(), call.name(), productUid, matchOf(call, match));
            siblings.add(node);

            activeOperationByElement.put(receiver.id(), operationUid);
            activeNodeByElement.put(receiver.id(), node);
            excludedParentByElement.remove(receiver.id());
        }

        snapshot.getProducts().addAll(products.values());
        snapshot.getContainers().addAll(containers.values());
        snapshot.getInterfaces().addAll(interfaces.values());
        snapshot.getOperations().addAll(operations.values());
        return snapshot;
    }

    private static void markExcluded(Call call, String parentPointer, Map<String, String> activeOperationByElement,
                                     Map<String, StructurizrSequencePauseContext.Call> activeNodeByElement,
                                     Map<String, String> excludedParentByElement) {
        String receiverId = call.receiverId();
        if (receiverId == null) {
            return;
        }
        activeOperationByElement.remove(receiverId);
        activeNodeByElement.remove(receiverId);
        excludedParentByElement.put(receiverId, parentPointer != null ? parentPointer : call.pointer());
    }

    private static ApiOperation resolveApi(Call call, Map<String, ApiOperation> apiByContainerKey,
                                           Map<String, List<ApiOperation>> apiByProductKey) {
        if (call.unknown()) {
            return null;
        }
        String operationKey = operationKey(call.type(), call.name());
        Element receiver = call.receiver();
        if (receiver.containerUid() != null) {
            ApiOperation inContainer = apiByContainerKey.get(receiver.containerUid() + "|" + operationKey);
            if (inContainer != null) {
                return inContainer;
            }
        }
        List<ApiOperation> inProduct = apiByProductKey.getOrDefault(
                lower(receiver.productCode()) + "|" + operationKey, List.of());
        return inProduct.size() == 1 ? inProduct.get(0) : null;
    }

    private static E2ESequenceSnapshot.ProductDraft product(String uid, Element receiver) {
        E2ESequenceSnapshot.ProductDraft draft = new E2ESequenceSnapshot.ProductDraft();
        draft.setUid(uid);
        draft.setExtUid(uid);
        draft.setName(firstNonBlank(receiver.productName(), uid));
        return draft;
    }

    private static E2ESequenceSnapshot.ContainerDraft container(String uid, String name, String productUid,
                                                                Element receiver) {
        E2ESequenceSnapshot.ContainerDraft draft = new E2ESequenceSnapshot.ContainerDraft();
        draft.setUid(uid);
        draft.setExtUid(uid);
        draft.setName(firstNonBlank(name, uid));
        draft.setProductUid(productUid);
        draft.setContext(receiver.pointer());
        return draft;
    }

    private static E2ESequenceSnapshot.InterfaceDraft anInterface(String uid, String code, String containerUid,
                                                                  Call call, ApiOperation api) {
        E2ESequenceSnapshot.InterfaceDraft draft = new E2ESequenceSnapshot.InterfaceDraft();
        draft.setUid(uid);
        draft.setExtUid(code);
        draft.setContainerUid(containerUid);
        draft.setName(api != null ? api.interfaceName() : call.type() + " " + call.name());
        draft.setProtocol(api != null ? api.protocol() : DEFAULT_PROTOCOL);
        draft.setContext(api != null ? api.pointer() : call.pointer());
        return draft;
    }

    private static E2ESequenceSnapshot.OperationDraft operation(String uid, String interfaceUid, Call call,
                                                                ApiOperation api, Match match) {
        E2ESequenceSnapshot.OperationDraft draft = new E2ESequenceSnapshot.OperationDraft();
        draft.setExtUid(uid);
        draft.setInterfaceUid(interfaceUid);
        draft.setName(call.name());
        draft.setType(call.type());
        if (api != null) {
            draft.setRps(api.rps());
            draft.setLatency(api.latency());
            draft.setErrorRate(api.errorRate());
        }
        draft.setConnectionOperationId(match != null ? match.operationId() : null);
        draft.setConnectionInterfaceId(match != null ? match.interfaceId() : null);
        draft.setMatchedOperation(match != null ? match.attributes() : null);
        draft.setContext(call.pointer());
        return draft;
    }

    // ---------------------------------------------------------------- helpers

    static String operationKey(String type, String name) {
        String path = name == null ? "" : name.trim().replaceAll("/+$", "");
        return (type == null ? "" : type.toUpperCase(Locale.ROOT)) + " " + path.toLowerCase(Locale.ROOT);
    }

    private static String matchKey(String productCode, String methodName, String methodType) {
        return String.join("|", lower(productCode), lower(methodName),
                methodType == null ? "" : methodType.toUpperCase(Locale.ROOT));
    }

    private static String lower(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static Double number(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private ArtifactNotice excluded(View view, String pointer, String reason) {
        return notice(EXCLUDE, "warning", Map.of("diagram", view.key(), "pointer", pointer, "reason", reason));
    }

    private ArtifactNotice notice(String code, String level, Map<String, Object> details) {
        String detailsJson;
        try {
            detailsJson = objectMapper.writeValueAsString(details);
        } catch (Exception e) {
            detailsJson = "{}";
        }
        Object pointer = details.get("pointer");
        return new ArtifactNotice(null, null, code, level, "transform", null, null, null, null,
                code, detailsJson, pointer != null ? pointer.toString() : null, null, null, null);
    }
}
