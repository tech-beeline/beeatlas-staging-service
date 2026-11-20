/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.transformer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.client.CapabilityServiceClient;
import ru.beeline.staging.client.ProductServiceClient;
import ru.beeline.staging.client.TechradarServiceClient;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.dto.notice.TransformResult;
import ru.beeline.staging.pipeline.StageContext;
import ru.beeline.staging.pipeline.structurizr.StructurizrParsingUtils;
import ru.beeline.staging.product.dto.ProductSummary;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static ru.beeline.staging.pipeline.structurizr.StructurizrParsingUtils.textOrNull;

/**
 * Раскладывает workspace.json в канонический снимок так же, как ветка BeeAtlas в check_api /
 * publish_system_relations structurizr-backend: контейнеры с API, интерфейсы, методы из спецификаций и SLA,
 * плюс технические возможности (как check_capability) и технологии техрадара (как check_technology).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StructurizrArchitectureTransformer implements ArtifactTransformer {

    public static final String MODULE_CODE = "structurizr-architecture-transformer";

    static final String NOTICE_SPEC_LOCAL = "transform.spec_local";
    static final String NOTICE_SPEC_UNREADABLE = "transform.spec_unreadable";
    static final String NOTICE_CAPABILITY_SKIPPED = "transform.capability_skipped";
    static final String NOTICE_TECHRADAR_UNAVAILABLE = "transform.techradar_unavailable";

    private static final String LANDSCAPE_SOURCE = "landscape";
    private static final Pattern SLA_METHOD_KEY_PATTERN =
            Pattern.compile("^(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\\b.*", Pattern.CASE_INSENSITIVE);
    private static final Pattern SLA_VALUE_HINT_PATTERN =
            Pattern.compile("rps|rpc|latency|error_rate", Pattern.CASE_INSENSITIVE);
    private static final Pattern DIGITS_ONLY_PATTERN = Pattern.compile("\\d+");
    private static final Pattern PARENTS_SPLIT_PATTERN = Pattern.compile("[\\s,;\\t]+");
    private static final Pattern TECHNOLOGY_SPLIT_PATTERN = Pattern.compile("[,;\\t]");

    private final ApiSpecMethodLoader apiSpecMethodLoader;
    private final ProductServiceClient productServiceClient;
    private final CapabilityServiceClient capabilityServiceClient;
    private final TechradarServiceClient techradarServiceClient;
    private final ObjectMapper objectMapper;

    @Override
    public String moduleCode() { return MODULE_CODE; }

    @Override
    public String description() { return "Builds the canonical architecture snapshot (containers/interfaces/methods/capabilities/technologies) from a Structurizr workspace"; }

    @Override
    public TransformResult transform(String artifactUid, String rawContent, StageContext context) throws Exception {
        JsonNode root = objectMapper.readTree(rawContent);
        String mnemonic = artifactUid.strip();

        JsonNode system = findTargetSystem(root, mnemonic);
        if (system == null) {
            // граф уже отверг документ без такой системы — сюда попадает только прогон мимо валидатора
            throw new IllegalStateException("В документе нет SoftwareSystem с properties.cmdb равным мнемонике "
                    + mnemonic);
        }

        List<ArtifactNotice> notices = new ArrayList<>();
        StructurizrArchitectureSnapshot snapshot = new StructurizrArchitectureSnapshot();
        snapshot.setProduct(productOf(system, artifactUid));
        Map<StructurizrArchitectureSnapshot.ContainerDraft, String> technologyFields = new IdentityHashMap<>();
        snapshot.setContainers(containersOf(system, root, mnemonic, notices, technologyFields));
        applyCapabilityFix(snapshot, mnemonic, notices);
        snapshot.setCapabilities(capabilitiesOf(system, root));
        snapshot.setTechnologies(technologiesOf(system, snapshot.getContainers(), technologyFields, notices));

        log.info("Transformed Structurizr architecture uid={}: containers={} capabilities={} technologies={}",
                artifactUid, snapshot.getContainers().size(), snapshot.getCapabilities().size(),
                snapshot.getTechnologies().size());
        return TransformResult.of(snapshot, notices);
    }

    private JsonNode findTargetSystem(JsonNode root, String mnemonic) {
        for (JsonNode system : root.path("model").path("softwareSystems")) {
            String cmdb = textOrNull(system.path("properties"), "cmdb");
            if (cmdb != null && cmdb.strip().equalsIgnoreCase(mnemonic)) {
                return system;
            }
        }
        return null;
    }

    private StructurizrArchitectureSnapshot.ProductDraft productOf(JsonNode system, String artifactUid) {
        JsonNode properties = system.path("properties");
        StructurizrArchitectureSnapshot.ProductDraft product = new StructurizrArchitectureSnapshot.ProductDraft();
        product.setUid(artifactUid);
        product.setName(textOrNull(system, "name"));
        product.setDescription(textOrNull(system, "description"));
        product.setVersion(textOrNull(properties, "version"));
        product.setAuthor(textOrNull(properties, "author"));
        return product;
    }

    // ---------------------------------------------------------------- контейнеры и интерфейсы

    private List<StructurizrArchitectureSnapshot.ContainerDraft> containersOf(JsonNode system, JsonNode root,
                                                                              String mnemonic, List<ArtifactNotice> notices,
                                                                              Map<StructurizrArchitectureSnapshot.ContainerDraft, String> technologyFields) {
        List<StructurizrArchitectureSnapshot.ContainerDraft> result = new ArrayList<>();
        for (JsonNode container : system.path("containers")) {
            if (isLandscape(container)) {
                continue;
            }
            String containerCode = codeOf(container, mnemonic);
            if (containerCode == null) {
                continue;
            }
            List<StructurizrArchitectureSnapshot.InterfaceDraft> interfaces = new ArrayList<>();
            for (JsonNode component : container.path("components")) {
                if (!"api".equalsIgnoreCase(textOrNull(component.path("properties"), "type"))) {
                    continue;
                }
                String interfaceCode = codeOf(component, containerCode);
                if (interfaceCode == null) {
                    continue;
                }
                interfaces.add(interfaceOf(component, interfaceCode, root, notices));
            }
            if (interfaces.isEmpty()) {
                // контейнер без API этой выгрузкой не публикуется — так же, как check_api
                continue;
            }
            StructurizrArchitectureSnapshot.ContainerDraft draft = new StructurizrArchitectureSnapshot.ContainerDraft();
            draft.setCode(containerCode);
            draft.setName(textOrNull(container, "name"));
            draft.setDescription(textOrNull(container, "description"));
            draft.setVersion(textOrNull(container.path("properties"), "version"));
            draft.setExtUid(textOrNull(container, "id"));
            draft.setInterfaces(interfaces);
            technologyFields.put(draft, textOrNull(container, "technology"));
            result.add(draft);
        }
        return result;
    }

    private static boolean isLandscape(JsonNode container) {
        return LANDSCAPE_SOURCE.equalsIgnoreCase(textOrNull(container.path("properties"), "source"));
    }

    /**
     * Код элемента до укорочения: {external_name}.{родитель} либо ext_{нормализованное имя}.{родитель}.
     * Имя приводится к нижнему регистру, каждый пробел и каждая точка заменяются на _ — как replace в check_api.
     */
    static String codeOf(JsonNode element, String parentCode) {
        String externalName = textOrNull(element.path("properties"), "external_name");
        if (externalName != null && !externalName.isBlank()) {
            return externalName + "." + parentCode;
        }
        String name = textOrNull(element, "name");
        if (name != null && !name.isBlank()) {
            return "ext_" + name.toLowerCase(Locale.ROOT).replace(" ", "_").replace(".", "_") + "." + parentCode;
        }
        return null;
    }

    private StructurizrArchitectureSnapshot.InterfaceDraft interfaceOf(JsonNode component, String interfaceCode,
                                                                       JsonNode root, List<ArtifactNotice> notices) {
        JsonNode properties = component.path("properties");
        StructurizrArchitectureSnapshot.InterfaceDraft draft = new StructurizrArchitectureSnapshot.InterfaceDraft();
        draft.setCode(interfaceCode);
        draft.setName(textOrNull(component, "name"));
        draft.setDescription(textOrNull(component, "description"));
        draft.setVersion(textOrNull(properties, "version"));
        draft.setProtocol(textOrNull(properties, "protocol"));
        draft.setCapabilityCode(textOrNull(properties, "tc"));
        draft.setSpecification(textOrNull(properties, "api_url"));
        draft.setExtUid(textOrNull(component, "id"));
        draft.setMethods(methodsOf(component, draft, root, notices));
        return draft;
    }

    private List<StructurizrArchitectureSnapshot.MethodDraft> methodsOf(JsonNode component,
                                                                        StructurizrArchitectureSnapshot.InterfaceDraft iface, JsonNode root, List<ArtifactNotice> notices) {
        List<StructurizrArchitectureSnapshot.MethodDraft> methods = new ArrayList<>();
        String specification = iface.getSpecification();
        if (specification != null && !specification.isBlank()) {
            ApiSpecMethodLoader.SpecMethods loaded = apiSpecMethodLoader.load(iface.getProtocol(), specification);
            switch (loaded.status()) {
                case OK -> loaded.methodNames().forEach(name -> {
                    StructurizrArchitectureSnapshot.MethodDraft method = new StructurizrArchitectureSnapshot.MethodDraft();
                    method.setName(name);
                    methods.add(method);
                });
                case LOCAL -> notices.add(warning(NOTICE_SPEC_LOCAL, loaded.reason(), iface.getCode()));
                case UNREADABLE -> notices.add(warning(NOTICE_SPEC_UNREADABLE, loaded.reason(), iface.getCode()));
                case UNSUPPORTED_PROTOCOL -> { /* другой protocol — методов из спецификации нет */ }
            }
        }
        applySla(component, root, methods, iface.getCode());
        return methods;
    }

    /** SLA поверх методов — оба стиля fill_sla_methods: customElements по metadata.ID и properties компонента. */
    private void applySla(JsonNode component, JsonNode root,
                          List<StructurizrArchitectureSnapshot.MethodDraft> methods, String interfaceCode) {
        Map<String, String> slaByMethodName = new LinkedHashMap<>();

        String componentId = textOrNull(component, "id");
        for (JsonNode element : root.path("model").path("customElements")) {
            if (componentId == null || !componentId.equals(textOrNull(element.path("metadata"), "ID"))) {
                continue;
            }
            element.path("properties").fields()
                    .forEachRemaining(property -> slaByMethodName.put(property.getKey(), property.getValue().asText()));
        }

        Iterator<Map.Entry<String, JsonNode>> componentProperties = component.path("properties").fields();
        while (componentProperties.hasNext()) {
            Map.Entry<String, JsonNode> property = componentProperties.next();
            String key = property.getKey();
            if (StructurizrParsingUtils.RESERVED_INTERFACE_PROPERTY_KEYS.contains(key.toLowerCase(Locale.ROOT))) {
                continue;
            }
            String value = property.getValue().asText();
            boolean looksLikeHttpMethod = SLA_METHOD_KEY_PATTERN.matcher(key.strip()).matches();
            boolean looksLikeDottedMethod = key.contains(".") && SLA_VALUE_HINT_PATTERN.matcher(value).find();
            if (looksLikeHttpMethod || looksLikeDottedMethod) {
                slaByMethodName.put(key, value);
            }
        }

        for (Map.Entry<String, String> sla : slaByMethodName.entrySet()) {
            try {
                applySlaEntry(sla.getKey(), sla.getValue(), methods);
            } catch (Exception e) {
                log.warn("Не разобралась строка SLA интерфейса {}: {}={} — {}",
                        interfaceCode, sla.getKey(), sla.getValue(), e.getMessage());
            }
        }
    }

    private void applySlaEntry(String methodName, String value,
                               List<StructurizrArchitectureSnapshot.MethodDraft> methods) {
        Map<String, String> parsed = StructurizrParsingUtils.parseSlaProperties(value);
        StructurizrArchitectureSnapshot.MethodDraft method = methods.stream()
                .filter(existing -> existing.getName() != null && existing.getName().equalsIgnoreCase(methodName))
                .findFirst()
                .orElseGet(() -> {
                    StructurizrArchitectureSnapshot.MethodDraft added = new StructurizrArchitectureSnapshot.MethodDraft();
                    added.setName(methodName);
                    methods.add(added);
                    return added;
                });
        if (parsed.containsKey("RPS")) {
            method.setRps(Double.parseDouble(parsed.get("RPS")));
        }
        if (parsed.containsKey("LATENCY")) {
            method.setLatency(Double.parseDouble(parsed.get("LATENCY")));
        }
        if (parsed.containsKey("ERROR_RATE")) {
            method.setErrorRate(Double.parseDouble(parsed.get("ERROR_RATE")));
        }
        if (parsed.containsKey("TC") && !parsed.get("TC").isBlank()) {
            method.setCapabilityCode(parsed.get("TC"));
        }
    }

    // ---------------------------------------------------------------- поправка implements по ответственности

    /**
     * Поправка capability, как в check_api перед publish_system_relations: implements остаётся, если он есть
     * в ответственности продукта; подменяется на {мнемоника}.{implements}, если там есть такой код; иначе снимается.
     * Сравнение с responsibility без учёта регистра, префикс — по alias продукта.
     */
    private void applyCapabilityFix(StructurizrArchitectureSnapshot snapshot, String mnemonic,
                                    List<ArtifactNotice> notices) {
        Set<String> responsibility;
        String canonicalMnemonic = mnemonic;
        try {
            ProductSummary product = productServiceClient.getProductInfo(mnemonic)
                    .orElseThrow(() -> new IllegalStateException("Продукт не найден в fdm-products: " + mnemonic));
            if (product.getAlias() != null && !product.getAlias().isBlank()) {
                canonicalMnemonic = product.getAlias().strip();
            }
            responsibility = new HashSet<>(capabilityServiceClient.fetchResponsibilityCodes(product.getId()));
        } catch (Exception e) {
            log.warn("Поправка implements не выполнена для {}: {}", mnemonic, e.getMessage());
            prefixShortCapabilityCodes(snapshot, canonicalMnemonic);
            notices.add(warning(NOTICE_CAPABILITY_SKIPPED,
                    "Поправка implements не выполнена, коды остаются как в workspace: " + e.getMessage(), mnemonic));
            return;
        }

        for (StructurizrArchitectureSnapshot.ContainerDraft container : snapshot.getContainers()) {
            for (StructurizrArchitectureSnapshot.InterfaceDraft iface : container.getInterfaces()) {
                iface.setCapabilityCode(fixCapabilityCode(iface.getCapabilityCode(), canonicalMnemonic, responsibility));
                for (StructurizrArchitectureSnapshot.MethodDraft method : iface.getMethods()) {
                    method.setCapabilityCode(fixCapabilityCode(method.getCapabilityCode(), canonicalMnemonic, responsibility));
                }
            }
        }
    }

    /** Коды без точки дополняются префиксом мнемоники. */
    static void prefixShortCapabilityCodes(StructurizrArchitectureSnapshot snapshot, String mnemonic) {
        if (snapshot == null || mnemonic == null || mnemonic.isBlank()) {
            return;
        }
        for (StructurizrArchitectureSnapshot.ContainerDraft container : snapshot.getContainers()) {
            for (StructurizrArchitectureSnapshot.InterfaceDraft iface : container.getInterfaces()) {
                iface.setCapabilityCode(ensurePrefixed(iface.getCapabilityCode(), mnemonic));
                for (StructurizrArchitectureSnapshot.MethodDraft method : iface.getMethods()) {
                    method.setCapabilityCode(ensurePrefixed(method.getCapabilityCode(), mnemonic));
                }
            }
        }
    }

    static String ensurePrefixed(String code, String mnemonic) {
        if (code == null || code.isBlank() || mnemonic == null || mnemonic.isBlank()) {
            return code == null || code.isBlank() ? null : code.strip();
        }
        String trimmed = code.strip();
        if (trimmed.contains(".")) {
            return trimmed;
        }
        return mnemonic.strip() + "." + trimmed;
    }

    static String fixCapabilityCode(String code, String mnemonic, Set<String> responsibility) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String trimmed = code.strip();
        String matched = findResponsibilityCode(responsibility, trimmed);
        if (matched != null) {
            return matched;
        }
        if (mnemonic != null && !mnemonic.isBlank()) {
            matched = findResponsibilityCode(responsibility, mnemonic.strip() + "." + trimmed);
            if (matched != null) {
                return matched;
            }
        }
        return null;
    }

    static String findResponsibilityCode(Set<String> responsibility, String code) {
        if (responsibility == null || code == null) {
            return null;
        }
        for (String item : responsibility) {
            if (item != null && item.equalsIgnoreCase(code)) {
                return item;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- технические возможности

    /**
     * Список found_capabilities, как в check_capability до публикации: компоненты type = capability с непустыми
     * code и parents из всех контейнеров системы, включая source = landscape.
     */
    private List<StructurizrArchitectureSnapshot.CapabilityDraft> capabilitiesOf(JsonNode system, JsonNode root) {
        String architect = textOrNull(root.path("model").path("properties"), "architect");
        String author = architect != null && !architect.isBlank() ? architect : "-";

        List<StructurizrArchitectureSnapshot.CapabilityDraft> result = new ArrayList<>();
        for (JsonNode container : system.path("containers")) {
            for (JsonNode component : container.path("components")) {
                JsonNode properties = component.path("properties");
                if (!"capability".equals(textOrNull(properties, "type"))) {
                    continue;
                }
                String code = textOrNull(properties, "code");
                String parentsRaw = textOrNull(properties, "parents");
                if (code == null || code.isBlank() || parentsRaw == null || parentsRaw.isBlank()) {
                    continue;
                }
                StructurizrArchitectureSnapshot.CapabilityDraft draft = new StructurizrArchitectureSnapshot.CapabilityDraft();
                draft.setCode(code);
                String name = textOrNull(component, "name");
                draft.setName(name != null && !name.isBlank() ? name : "Default capability name");
                String description = textOrNull(component, "description");
                draft.setDescription(description != null && !description.isBlank()
                        ? description : "Default capability description");
                draft.setAuthor(author);
                draft.setOwner(author);
                draft.setStatus("Approved");
                draft.setParents(PARENTS_SPLIT_PATTERN.splitAsStream(parentsRaw.strip())
                        .filter(parent -> !parent.isBlank())
                        .toList());
                String version = textOrNull(properties, "version");
                draft.setVersion(version != null && !version.isBlank() ? version : "1.0");
                draft.setGoalFrom(textOrNull(properties, "goal_from"));
                draft.setGoalTo(textOrNull(properties, "goal_to"));
                draft.setExtUid(textOrNull(component, "id"));
                result.add(draft);
            }
        }
        return result;
    }

    // ---------------------------------------------------------------- технологии

    /**
     * Технологии техрадара по полю technology контейнеров (кроме landscape), отбор как check_tr + check_technology:
     * в снимок входит технология, чей label в нижнем регистре равен фрагменту, в который он вошёл как подстрока.
     * Плоский список берёт технологии всех контейнеров системы, включая контейнеры без API; контейнеру снимка
     * записываются технологии его собственного поля technology по тем же правилам.
     */
    private List<StructurizrArchitectureSnapshot.TechnologyDraft> technologiesOf(JsonNode system,
                                                                                 List<StructurizrArchitectureSnapshot.ContainerDraft> containers,
                                                                                 Map<StructurizrArchitectureSnapshot.ContainerDraft, String> technologyFields,
                                                                                 List<ArtifactNotice> notices) {
        List<TechradarServiceClient.TechEntry> catalog;
        try {
            catalog = techradarServiceClient.fetchAllTech();
        } catch (Exception e) {
            log.warn("Каталог техрадара не прочитан: {}", e.getMessage());
            notices.add(warning(NOTICE_TECHRADAR_UNAVAILABLE,
                    "Каталог техрадара не прочитан, технологии не выгружаются: " + e.getMessage(), null));
            return List.of();
        }

        for (StructurizrArchitectureSnapshot.ContainerDraft container : containers) {
            container.setTechnologies(containerTechnologiesOf(fragmentsOf(technologyFields.get(container)), catalog));
        }

        Set<String> fragments = new LinkedHashSet<>();
        for (JsonNode container : system.path("containers")) {
            if (isLandscape(container)) {
                continue;
            }
            fragments.addAll(fragmentsOf(textOrNull(container, "technology")));
        }

        Set<String> matchedFragments = new LinkedHashSet<>();
        for (String fragment : fragments) {
            if (matchesCatalog(fragment, catalog)) {
                matchedFragments.add(fragment);
            }
        }

        List<StructurizrArchitectureSnapshot.TechnologyDraft> result = new ArrayList<>();
        Set<Long> seenIds = new HashSet<>();
        for (TechradarServiceClient.TechEntry tech : catalog) {
            if (matchedFragments.contains(tech.label().toLowerCase(Locale.ROOT)) && seenIds.add(tech.id())) {
                result.add(technologyDraftOf(tech));
            }
        }
        return result;
    }

    /** Технологии одного контейнера: порядок — порядок фрагментов его поля technology, одна технология — один раз. */
    private static List<StructurizrArchitectureSnapshot.TechnologyDraft> containerTechnologiesOf(
            Set<String> fragments, List<TechradarServiceClient.TechEntry> catalog) {
        List<StructurizrArchitectureSnapshot.TechnologyDraft> result = new ArrayList<>();
        Set<Long> seenIds = new HashSet<>();
        for (String fragment : fragments) {
            if (!matchesCatalog(fragment, catalog)) {
                continue;
            }
            for (TechradarServiceClient.TechEntry tech : catalog) {
                if (fragment.equals(tech.label().toLowerCase(Locale.ROOT)) && seenIds.add(tech.id())) {
                    result.add(technologyDraftOf(tech));
                }
            }
        }
        return result;
    }

    private static Set<String> fragmentsOf(String technology) {
        Set<String> fragments = new LinkedHashSet<>();
        if (technology == null || technology.isBlank()) {
            return fragments;
        }
        for (String piece : TECHNOLOGY_SPLIT_PATTERN.split(technology)) {
            String fragment = piece.strip().toLowerCase(Locale.ROOT);
            if (fragment.isEmpty() || DIGITS_ONLY_PATTERN.matcher(fragment).matches()) {
                continue;
            }
            fragments.add(fragment);
        }
        return fragments;
    }

    private static boolean matchesCatalog(String fragment, List<TechradarServiceClient.TechEntry> catalog) {
        return catalog.stream().anyMatch(tech -> fragment.contains(tech.label().toLowerCase(Locale.ROOT)));
    }

    private static StructurizrArchitectureSnapshot.TechnologyDraft technologyDraftOf(
            TechradarServiceClient.TechEntry tech) {
        StructurizrArchitectureSnapshot.TechnologyDraft draft = new StructurizrArchitectureSnapshot.TechnologyDraft();
        draft.setId(tech.id());
        draft.setLabel(tech.label());
        return draft;
    }

    private ArtifactNotice warning(String code, String reason, String entityUid) {
        String details;
        try {
            details = objectMapper.writeValueAsString(Map.of("reason", reason == null ? "" : reason));
        } catch (Exception e) {
            details = "{}";
        }
        return new ArtifactNotice(null, null, code, "warning", "transform",
                null, null, entityUid, null, reason, details, null, null, null, null);
    }
}
