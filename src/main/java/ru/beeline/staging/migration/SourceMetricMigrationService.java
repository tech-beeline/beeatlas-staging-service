/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.migration;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.beeline.staging.client.ProductServiceClient;
import ru.beeline.staging.client.SourceMetricClient;
import ru.beeline.staging.product.dto.ContainerMetricDto;
import ru.beeline.staging.product.dto.ContainerWithInterfacesSummary;
import ru.beeline.staging.product.dto.DiscoveredInterfaceMetricDto;
import ru.beeline.staging.product.dto.DiscoveredInterfaceSummary;
import ru.beeline.staging.product.dto.InterfaceMetricDto;
import ru.beeline.staging.product.dto.ProductAliasSummary;
import ru.beeline.staging.product.dto.ProductInterfaceSummary;
import ru.beeline.staging.product.dto.ProductMetricDto;
import ru.beeline.staging.product.dto.ProductSummary;
import ru.beeline.staging.product.dto.SourceMetricDto;
import ru.beeline.staging.sparx.SparxSourceMetricRepository;
import ru.beeline.staging.sparx.dto.SourceMetricRow;

import java.io.BufferedWriter;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
public class SourceMetricMigrationService {

    private static final Pattern GRAFANA_DASHBOARD_PATTERN = Pattern.compile("/d(?:-solo)?/([^/?#]+)");
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^a-z0-9]+");
    private static final DateTimeFormatter RUN_ID_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private static final Set<String> URL_STOP_WORDS = Set.of(
            "https", "http", "inside", "beeline", "ru", "opensearch", "prometheus",
            "template", "api", "queries", "query", "orgid", "var", "grafana", "dashboard",
            "dashbord", "monitoring", "e2e", "processa", "podkljuchenie", "uslugi", "gf",
            "soap", "fdm", "copy", "from", "to");

    private static final String ENTITY_PRODUCT = SourceMetricEntityTypeResolver.PRODUCT;
    private static final String ENTITY_CONTAINER = SourceMetricEntityTypeResolver.CONTAINER;
    private static final String ENTITY_INTERFACE = SourceMetricEntityTypeResolver.INTERFACE;
    private static final String ENTITY_DISCOVERED_INTERFACE = "discovered-interface";

    private static final String STAGE_SPARX_READ = "SPARX_READ";
    private static final String STAGE_CURRENT_STATE_READ = "CURRENT_STATE_READ";
    private static final String STAGE_PRODUCT_LOOKUP = "PRODUCT_LOOKUP";
    private static final String STAGE_CONTAINER_LOOKUP = "CONTAINER_LOOKUP";
    private static final String STAGE_INTERFACE_LOOKUP = "INTERFACE_LOOKUP";
    private static final String STAGE_WRITE = "WRITE";
    private static final String STAGE_RECONCILE = "RECONCILE";
    private static final String STAGE_REPORT_DIR = "REPORT_DIR";
    private static final String STAGE_SNAPSHOT_WRITE = "SNAPSHOT_WRITE";
    private static final String STAGE_REPORT_WRITE = "REPORT_WRITE";

    private final SparxSourceMetricRepository sparxSourceMetricRepository;
    private final SourceMetricClient sourceMetricClient;
    private final ProductServiceClient productServiceClient;
    private final ObjectMapper objectMapper;
    private final String reportDir;

    public SourceMetricMigrationService(SparxSourceMetricRepository sparxSourceMetricRepository,
                                        SourceMetricClient sourceMetricClient,
                                        ProductServiceClient productServiceClient,
                                        ObjectMapper objectMapper,
                                        @Value("${staging.migration.source-metric.report-dir}") String reportDir) {
        this.sparxSourceMetricRepository = sparxSourceMetricRepository;
        this.sourceMetricClient = sourceMetricClient;
        this.productServiceClient = productServiceClient;
        this.objectMapper = objectMapper;
        this.reportDir = reportDir;
    }

    public SourceMetricMigrationReport migrate(boolean dryRun) {
        String startedAt = Instant.now().toString();
        log.info("Source metric migration started: dryRun={}", dryRun);

        List<SourceMetricMigrationError> errors = new ArrayList<>();
        List<SourceMetricMigrationItem> items = new ArrayList<>();

        List<SourceMetricRow> rows = readSparxRows(errors);
        logSparxRows(rows);

        boolean currentStateAvailable = true;
        SourceMetricDto current = new SourceMetricDto();
        Map<TargetKey, CurrentValue> currentByKey = Map.of();
        try {
            current = sourceMetricClient.fetchAll();
            currentByKey = indexCurrent(current);
            log.info("fdm-products current source_metric values received: products={}, containers={}, interfaces={}, "
                            + "discoveredInterfaces={}",
                    nullSafe(current.getProducts()).size(),
                    nullSafe(current.getContainers()).size(),
                    nullSafe(current.getInterfaces()).size(),
                    nullSafe(current.getDiscoveredInterfaces()).size());
        } catch (Exception e) {
            currentStateAvailable = false;
            log.error("Source metric migration: failed to fetch current source_metric values", e);
            addError(errors, STAGE_CURRENT_STATE_READ, null, null, null,
                    "Failed to fetch current source_metric values from fdm-products: " + e.getMessage(), e);
        }

        SourceMetricSnapshot snapshot = buildSnapshot(current, startedAt);
        DiscoveredCatalog discoveredCatalog = new DiscoveredCatalog(errors);

        List<ProductSummary> products = List.of();
        Map<String, String> productAliases = new LinkedHashMap<>();
        boolean productListAvailable = true;
        try {
            products = productServiceClient.listProducts();
            for (ProductSummary product : products) {
                String alias = trimToNull(product.getAlias());
                if (alias != null) {
                    productAliases.putIfAbsent(normalize(alias), alias);
                }
            }
        } catch (Exception e) {
            productListAvailable = false;
            log.error("Source metric migration: failed to fetch product list for key decomposition", e);
            addError(errors, STAGE_PRODUCT_LOOKUP, null, null, null,
                    "Failed to fetch product list for key decomposition: " + e.getMessage(), e);
        }

        SourceMetricKeyParser keyParser = new SourceMetricKeyParser(productAliases.values());
        List<Candidate> candidates = new ArrayList<>();
        Set<String> productUids = new LinkedHashSet<>();
        Set<String> containerProducts = new LinkedHashSet<>();
        Set<String> interfaceProducts = new LinkedHashSet<>();
        Set<String> guidInterfaceUids = new LinkedHashSet<>();

        for (SourceMetricRow row : rows) {
            String level = SourceMetricEntityTypeResolver.resolve(row);
            if (!SourceMetricEntityTypeResolver.isSupported(level)) {
                items.add(rowItem(row, level, SourceMetricMigrationStatus.SKIP_UNSUPPORTED_LEVEL,
                        "unsupported entity level: stereotype=" + row.getStereotype()
                                + ", objectType=" + row.getObjectType()));
                continue;
            }
            if (!isValidGrafanaUrl(row.getApiMetricTemplate())) {
                items.add(rowItem(row, level, SourceMetricMigrationStatus.SKIP_INVALID_URL,
                        "not a valid Grafana dashboard URL"));
                continue;
            }
            String uid = trimToNull(row.getUid());
            if (uid == null) {
                items.add(rowItem(row, level, SourceMetricMigrationStatus.SKIP_ENTITY_NOT_FOUND, "empty uid"));
                continue;
            }

            SourceMetricKey key = keyParser.parse(row, level);
            candidates.add(new Candidate(row, level, uid, key));
            if (!ENTITY_PRODUCT.equals(level)) {
                containerProducts.addAll(contextProducts(row, productAliases));
            }

            if (ENTITY_PRODUCT.equals(level)) {
                productUids.add(uid);
            } else if (ENTITY_CONTAINER.equals(level)) {
                if (key.productAlias() != null) {
                    containerProducts.add(key.productAlias());
                }
            } else if (key.guidOnly()) {
                guidInterfaceUids.add(uid);
            } else if (key.productAlias() != null) {
                interfaceProducts.add(key.productAlias());
            }
        }

        log.info("Sparx source-metric classification: supported={}, unsupportedLevel={}, invalidUrl={}, emptyUid={}, guidInterfaces={}",
                candidates.size(),
                countStatus(items, SourceMetricMigrationStatus.SKIP_UNSUPPORTED_LEVEL),
                countStatus(items, SourceMetricMigrationStatus.SKIP_INVALID_URL),
                countStatus(items, SourceMetricMigrationStatus.SKIP_ENTITY_NOT_FOUND),
                guidInterfaceUids.size());

        if (!currentStateAvailable) {
            for (Candidate candidate : candidates) {
                items.add(rowItem(candidate.row(), candidate.level(),
                        SourceMetricMigrationStatus.SKIP_CURRENT_STATE_UNAVAILABLE,
                        "current source_metric state is unavailable; write skipped"));
            }
            ReportFiles files = resolveReportFiles(errors);
            return finalizeReport(dryRun, startedAt, rows.size(), items, errors, false,
                    false, 0, 0, files, null);
        }

        Map<TargetKey, List<TargetRef>> catalog = new LinkedHashMap<>();
        Set<String> failedProductAliases = new LinkedHashSet<>();
        buildProductCatalog(productUids, catalog, failedProductAliases, errors);

        List<ContainerRef> containerCatalog = new ArrayList<>();
        if (productListAvailable) {
            Map<String, List<String>> containerCodesByProduct = buildContainerInterfaceCatalog(
                    containerProducts, interfaceProducts, catalog, failedProductAliases, errors,
                    containerCatalog);
            candidates = resolveCandidateKeys(candidates, keyParser, containerCodesByProduct);
        } else {
            List<Candidate> adjusted = new ArrayList<>();
            for (Candidate candidate : candidates) {
                if (!ENTITY_PRODUCT.equals(candidate.level()) && candidate.key().productAlias() != null) {
                    adjusted.add(candidate.withKey(new SourceMetricKey(candidate.key().level(),
                            candidate.key().productAlias(), null, null, candidate.key().rawSuffix(),
                            candidate.key().guidOnly(), true, "product list is unavailable")));
                } else {
                    adjusted.add(candidate);
                }
            }
            candidates = adjusted;
        }

        AtomicBoolean guidScanFailed = new AtomicBoolean(false);
        buildGuidInterfaceCatalog(guidInterfaceUids, products, catalog, failedProductAliases, errors, guidScanFailed);
        addCurrentTargets(current, catalog);

        Map<TargetIdentity, List<Candidate>> candidatesByTarget = new LinkedHashMap<>();
        Map<TargetIdentity, TargetRef> targetsById = new LinkedHashMap<>();
        for (Candidate candidate : candidates) {
            SourceMetricKey key = candidate.key();
            List<String> contextProducts = contextProducts(candidate.row(), productAliases);
            List<TargetRef> exact = resolveExactTargets(candidate, catalog);
            List<TargetRef> targets = exact;

            if (exact.size() > 1) {
                List<TargetRef> sameUrl = findCrossLevelContainers(candidate, current);
                if (sameUrl.size() == 1) {
                    TargetRef container = sameUrl.get(0);
                    items.add(crossLevelItem(candidate, container,
                            "container " + container.uid() + " already carries the same source_metric"));
                    continue;
                }
                if (sameUrl.size() > 1) {
                    items.add(rowItem(candidate.row(), candidate.level(),
                            SourceMetricMigrationStatus.SKIP_CONFLICT,
                            "multiple fdm-products containers carry the same source_metric: "
                                    + describeTargets(sameUrl)));
                    continue;
                }

                List<TargetRef> scoped = exact.stream()
                        .filter(target -> contextProducts.stream()
                                .anyMatch(product -> normalizedEquals(target.productAlias(), product)))
                        .toList();
                if (scoped.size() == 1) {
                    targets = scoped;
                } else if (scoped.size() > 1) {
                    items.add(rowItem(candidate.row(), candidate.level(),
                            SourceMetricMigrationStatus.SKIP_CONFLICT,
                            "multiple fdm-products entities for level=" + candidate.level()
                                    + ", uid=" + candidate.uid()
                                    + " in EA context product(s)=" + contextProducts + ": "
                                    + describeTargets(scoped)));
                    continue;
                } else {
                    List<TargetRef> crossLevel = findContextContainers(
                            candidate, contextProducts, containerCatalog);
                    if (crossLevel.isEmpty()) {
                        crossLevel = findUrlContainers(candidate, contextProducts, containerCatalog);
                    }
                    if (!crossLevel.isEmpty()) {
                        items.add(crossLevelItem(candidate, crossLevel,
                                "container candidate(s) for EA context product(s)="
                                        + contextProducts + ": " + describeTargets(crossLevel)));
                        continue;
                    }
                    items.add(rowItem(candidate.row(), candidate.level(),
                            SourceMetricMigrationStatus.SKIP_CONFLICT,
                            "multiple fdm-products entities for level=" + candidate.level()
                                    + ", uid=" + candidate.uid() + ": " + describeTargets(exact)));
                    continue;
                }
            } else if (exact.isEmpty() && !key.unresolved()) {
                targets = resolveDecomposedTargets(candidate, catalog);
            }

            if (targets.isEmpty()) {
                if (!key.guidOnly() && key.productAlias() != null
                        && failedProductAliases.contains(normalize(key.productAlias()))) {
                    items.add(rowItem(candidate.row(), candidate.level(),
                            SourceMetricMigrationStatus.SKIP_LOOKUP_FAILED,
                            "fdm-products lookup failed for level=" + candidate.level()
                                    + ", product=" + key.productAlias()));
                    continue;
                }
                List<TargetRef> discovered = resolveDiscoveredTargets(candidate, discoveredCatalog);
                if (!discovered.isEmpty()) {
                    if (ENTITY_INTERFACE.equals(candidate.level()) && discovered.size() > 1) {
                        items.add(rowItem(candidate.row(), candidate.level(),
                                SourceMetricMigrationStatus.SKIP_CONFLICT,
                                "multiple discovered interfaces for level=" + candidate.level()
                                        + ", uid=" + candidate.uid() + ", product=" + key.productAlias()
                                        + ": " + describeTargets(discovered)));
                        continue;
                    }
                    for (TargetRef target : discovered) {
                        TargetIdentity identity = new TargetIdentity(target.entityType(), target.id());
                        candidatesByTarget.computeIfAbsent(identity, ignored -> new ArrayList<>()).add(candidate);
                        targetsById.putIfAbsent(identity, target);
                    }
                    continue;
                }
                if (discoveredCatalog.failed(key.productAlias())) {
                    items.add(rowItem(candidate.row(), candidate.level(),
                            SourceMetricMigrationStatus.SKIP_LOOKUP_FAILED,
                            "discovered interface lookup failed for level=" + candidate.level()
                                    + ", product=" + key.productAlias()));
                    continue;
                }
                if (key.unresolved()) {
                    items.add(rowItem(candidate.row(), candidate.level(),
                            SourceMetricMigrationStatus.SKIP_KEY_UNRESOLVED, key.reason()));
                    continue;
                }
                if (key.guidOnly()) {
                    List<TargetRef> sameUrl = findCrossLevelContainers(candidate, current);
                    if (sameUrl.size() == 1) {
                        TargetRef container = sameUrl.get(0);
                        items.add(crossLevelItem(candidate, container,
                                "container " + container.uid()
                                        + " already carries the same source_metric"));
                        continue;
                    }
                    if (sameUrl.size() > 1) {
                        items.add(rowItem(candidate.row(), candidate.level(),
                                SourceMetricMigrationStatus.SKIP_CONFLICT,
                                "multiple fdm-products containers carry the same source_metric: "
                                        + describeTargets(sameUrl)));
                        continue;
                    }
                    List<TargetRef> crossLevel = findContextContainers(
                            candidate, contextProducts, containerCatalog);
                    if (crossLevel.isEmpty()) {
                        crossLevel = findUrlContainers(candidate, contextProducts, containerCatalog);
                    }
                    if (!crossLevel.isEmpty()) {
                        items.add(crossLevelItem(candidate, crossLevel,
                                "container candidate(s) for EA context product(s)="
                                        + contextProducts + ": " + describeTargets(crossLevel)));
                        continue;
                    }
                    String reason = "fdm-products entity not found: level=" + candidate.level()
                            + ", uid=" + candidate.uid();
                    if (guidScanFailed.get()) {
                        reason += "; some product interface lookups failed";
                    }
                    items.add(rowItem(candidate.row(), candidate.level(),
                            SourceMetricMigrationStatus.SKIP_ENTITY_NOT_FOUND, reason));
                    continue;
                }
                items.add(rowItem(candidate.row(), candidate.level(),
                        SourceMetricMigrationStatus.SKIP_ENTITY_NOT_FOUND,
                        "fdm-products entity not found: level=" + candidate.level()
                                + ", uid=" + candidate.uid()
                                + (key.hasDecomposedKey() ? ", decomposed=" + key.entityCode() : "")));
                continue;
            }
            if (targets.size() > 1) {
                items.add(rowItem(candidate.row(), candidate.level(),
                        SourceMetricMigrationStatus.SKIP_CONFLICT,
                        "multiple fdm-products entities for level=" + candidate.level()
                                + ", uid=" + candidate.uid() + ": " + describeTargets(targets)));
                continue;
            }

            TargetRef target = targets.get(0);
            TargetIdentity identity = new TargetIdentity(target.entityType(), target.id());
            candidatesByTarget.computeIfAbsent(identity, ignored -> new ArrayList<>()).add(candidate);
            targetsById.putIfAbsent(identity, target);
        }

        if (!candidatesByTarget.isEmpty()) {
            log.info("fdm-products target catalog: matchedTargets={}", candidatesByTarget.size());
        }

        List<PlannedAction> actions = planActions(candidatesByTarget, targetsById, currentByKey, items);

        ReportFiles files = resolveReportFiles(errors);
        boolean snapshotCreated = false;
        if (files != null) {
            snapshotCreated = writeSnapshot(snapshot, files.snapshotPath(), errors);
        }

        String reconciliationError = null;
        if (dryRun) {
            for (PlannedAction action : actions) {
                items.add(dryRunItem(action));
            }
        } else if (!snapshotCreated) {
            for (PlannedAction action : actions) {
                if (action.status() == SourceMetricMigrationStatus.UNCHANGED) {
                    items.add(actionItem(action, SourceMetricMigrationStatus.UNCHANGED,
                            SourceMetricMigrationOutcome.SUCCESS, false, true, null));
                } else {
                    items.add(actionItem(action, SourceMetricMigrationStatus.SKIP_SNAPSHOT_FAILED,
                            SourceMetricMigrationOutcome.SKIPPED, false, null,
                            "snapshot was not created; write skipped"));
                }
            }
        } else {
            List<AppliedWrite> appliedWrites = applyActions(actions, items, errors);
            if (!appliedWrites.isEmpty()) {
                reconciliationError = reconcile(appliedWrites, errors);
            }
        }

        return finalizeReport(dryRun, startedAt, rows.size(), items, errors, true,
                snapshotCreated, discoveredCatalog.catalogSize(), discoveredCatalog.productsLookedUp(),
                files, reconciliationError);
    }

    private List<SourceMetricRow> readSparxRows(List<SourceMetricMigrationError> errors) {
        try {
            List<SourceMetricRow> rows = sparxSourceMetricRepository.findAll();
            log.info("Sparx source-metric rows read: total={}", rows.size());
            return rows;
        } catch (Exception e) {
            log.error("Source metric migration: failed to read data from Sparx EA", e);
            addError(errors, STAGE_SPARX_READ, null, null, null,
                    "Failed to read data from Sparx EA: " + e.getMessage(), e);
            return List.of();
        }
    }

    private void logSparxRows(List<SourceMetricRow> rows) {
        Map<String, Long> byLevel = rows.stream()
                .collect(Collectors.groupingBy(SourceMetricEntityTypeResolver::resolve,
                        LinkedHashMap::new, Collectors.counting()));
        log.info("Sparx source-metric rows received: total={}, byLevel={}", rows.size(), byLevel);
        for (SourceMetricRow row : rows) {
            log.info("Sparx source-metric row: objectId={}, eaGuid={}, name={}, uid={}, level={}, "
                            + "stereotype={}, objectType={}, url={}",
                    row.getObjectId(), row.getEaGuid(), row.getName(), row.getUid(),
                    SourceMetricEntityTypeResolver.resolve(row), row.getStereotype(),
                    row.getObjectType(), row.getApiMetricTemplate());
        }
    }

    private void buildProductCatalog(Set<String> productUids,
                                     Map<TargetKey, List<TargetRef>> catalog,
                                     Set<String> failedProductAliases,
                                     List<SourceMetricMigrationError> errors) {
        if (productUids.isEmpty()) {
            return;
        }
        try {
            for (ProductAliasSummary product : productServiceClient.getByAliases(List.copyOf(productUids))) {
                if (product.getId() != null && product.getAlias() != null) {
                    addTarget(catalog, key(ENTITY_PRODUCT, product.getAlias()),
                            new TargetRef(ENTITY_PRODUCT, product.getId().longValue(), product.getAlias(),
                                    product.getAlias(), null));
                }
            }
        } catch (Exception e) {
            failedProductAliases.addAll(productUids.stream().map(SourceMetricMigrationService::normalize).toList());
            log.warn("Source metric migration: product lookup failed", e);
            addError(errors, STAGE_PRODUCT_LOOKUP, ENTITY_PRODUCT, null, null,
                    "Failed to fetch products from fdm-products: " + e.getMessage(), e);
        }
    }

    private Map<String, List<String>> buildContainerInterfaceCatalog(
            Set<String> containerProducts,
            Set<String> interfaceProducts,
            Map<TargetKey, List<TargetRef>> catalog,
            Set<String> failedProductAliases,
            List<SourceMetricMigrationError> errors,
            List<ContainerRef> containerCatalog) {

        Set<String> allProducts = new LinkedHashSet<>();
        allProducts.addAll(containerProducts);
        allProducts.addAll(interfaceProducts);
        Map<String, List<String>> containerCodesByProduct = new LinkedHashMap<>();

        for (String productAlias : allProducts) {
            String alias = trimToNull(productAlias);
            if (alias == null) {
                continue;
            }
            try {
                List<ContainerWithInterfacesSummary> containers = productServiceClient.listContainersByProduct(alias);
                List<String> containerCodes = new ArrayList<>();
                for (ContainerWithInterfacesSummary container : nullSafe(containers)) {
                    String containerCode = trimToNull(container.getCode());
                    if (containerCode == null) {
                        continue;
                    }
                    containerCodes.add(containerCode);
                    containerCatalog.add(new ContainerRef(
                            container.getId() != null ? container.getId().longValue() : null,
                            containerCode, container.getName(), alias));
                    addTarget(catalog, key(ENTITY_CONTAINER, containerCode),
                            new TargetRef(ENTITY_CONTAINER,
                                    container.getId() != null ? container.getId().longValue() : null,
                                    containerCode, alias, containerCode));
                    for (ProductInterfaceSummary productInterface : nullSafe(container.getInterfaces())) {
                        String interfaceCode = trimToNull(productInterface.getCode());
                        if (interfaceCode == null) {
                            continue;
                        }
                        addTarget(catalog, key(ENTITY_INTERFACE, interfaceCode),
                                new TargetRef(ENTITY_INTERFACE,
                                        productInterface.getId() != null
                                                ? productInterface.getId().longValue() : null,
                                        interfaceCode, alias, containerCode));
                    }
                }
                containerCodesByProduct.put(normalize(alias), containerCodes);
                log.info("fdm-products containers loaded: product={}, containers={}", alias, containerCodes.size());
            } catch (Exception e) {
                failedProductAliases.add(normalize(alias));
                String stage = containsNormalized(interfaceProducts, alias)
                        ? STAGE_INTERFACE_LOOKUP : STAGE_CONTAINER_LOOKUP;
                log.warn("Source metric migration: container/interface lookup failed for product={}", alias, e);
                addError(errors, stage, null, null, null,
                        "Failed to fetch product containers: alias=" + alias + ": " + e.getMessage(), e);
            }
        }
        return containerCodesByProduct;
    }

    private List<Candidate> resolveCandidateKeys(List<Candidate> candidates,
                                                 SourceMetricKeyParser keyParser,
                                                 Map<String, List<String>> containerCodesByProduct) {
        List<Candidate> resolved = new ArrayList<>();
        for (Candidate candidate : candidates) {
            SourceMetricKey key = candidate.key();
            if (key.unresolved() || key.guidOnly() || ENTITY_PRODUCT.equals(candidate.level())
                    || key.productAlias() == null) {
                resolved.add(candidate);
                continue;
            }
            List<String> containerCodes = containerCodesByProduct.getOrDefault(
                    normalize(key.productAlias()), List.of());
            SourceMetricKey resolvedKey = keyParser.resolveContainer(key, containerCodes);
            resolved.add(candidate.withKey(resolvedKey));
        }
        return resolved;
    }

    private void buildGuidInterfaceCatalog(Set<String> guidUids,
                                           List<ProductSummary> products,
                                           Map<TargetKey, List<TargetRef>> catalog,
                                           Set<String> failedProductAliases,
                                           List<SourceMetricMigrationError> errors,
                                           AtomicBoolean scanFailed) {
        if (guidUids.isEmpty()) {
            return;
        }
        Set<String> normalizedGuids = guidUids.stream().map(SourceMetricMigrationService::normalize)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        for (ProductSummary product : products) {
            String alias = trimToNull(product.getAlias());
            if (alias == null) {
                continue;
            }
            try {
                for (ProductInterfaceSummary productInterface : productServiceClient.listInterfacesByProduct(alias)) {
                    String code = trimToNull(productInterface.getCode());
                    if (code == null || !normalizedGuids.contains(normalize(code))) {
                        continue;
                    }
                    addTarget(catalog, key(ENTITY_INTERFACE, code),
                            new TargetRef(ENTITY_INTERFACE,
                                    productInterface.getId() != null
                                            ? productInterface.getId().longValue() : null,
                                    code, alias, null));
                }
            } catch (Exception e) {
                failedProductAliases.add(normalize(alias));
                if (isNotFoundLookup(e)) {
                    log.warn("Source metric migration: product={} is not found in fdm-products; "
                            + "interface scan skipped", alias);
                } else {
                    scanFailed.set(true);
                    log.warn("Source metric migration: interface lookup failed for product={}", alias, e);
                    addError(errors, STAGE_INTERFACE_LOOKUP, ENTITY_INTERFACE, null, null,
                            "Failed to fetch interfaces for product=" + alias + ": " + e.getMessage(), e);
                }
            }
        }
    }

    private List<TargetRef> resolveExactTargets(Candidate candidate, Map<TargetKey, List<TargetRef>> catalog) {
        SourceMetricKey key = candidate.key();
        List<TargetRef> exact = catalog.getOrDefault(key(candidate.level(), candidate.uid()), List.of());
        if (exact.isEmpty()) {
            return List.of();
        }
        if (key.productAlias() != null && !ENTITY_PRODUCT.equals(candidate.level())) {
            List<TargetRef> scoped = exact.stream()
                    .filter(target -> normalizedEquals(target.productAlias(), key.productAlias()))
                    .toList();
            if (!scoped.isEmpty()) {
                return scoped;
            }
        }
        return exact;
    }

    private List<TargetRef> resolveDecomposedTargets(Candidate candidate, Map<TargetKey, List<TargetRef>> catalog) {
        SourceMetricKey key = candidate.key();
        if (!key.hasDecomposedKey()) {
            return List.of();
        }
        List<TargetRef> decomposed = catalog.getOrDefault(key(candidate.level(), key.entityCode()), List.of());
        List<TargetRef> matched = decomposed.stream()
                .filter(target -> key.productAlias() == null
                        || normalizedEquals(target.productAlias(), key.productAlias()))
                .filter(target -> !ENTITY_INTERFACE.equals(candidate.level())
                        || normalizedEquals(target.containerCode(), key.containerCode()))
                .toList();
        if (matched.size() > 1) {
            String code = trimToNull(key.entityCode());
            List<TargetRef> exactCase = matched.stream()
                    .filter(target -> Objects.equals(trimToNull(target.uid()), code))
                    .toList();
            if (exactCase.size() == 1) {
                return exactCase;
            }
        }
        return matched;
    }

    /**
     * Ленивый каталог discovered-интерфейсов: перечисление по продукту
     * ({@code GET /api/v2/product/{cmdb}/interface/sparx}) с кэшем на прогон.
     *
     * <p>{@code GET /api/v1/source-metric} для обнаружения целей не подходит: он возвращает только
     * сущности с уже заполненным {@code source_metric}, то есть не может найти те discovered-интерфейсы,
     * которые миграция должна заполнить.
     */
    private final class DiscoveredCatalog {

        private final Map<String, List<DiscoveredRef>> byProduct = new LinkedHashMap<>();
        private final Set<String> failedProducts = new LinkedHashSet<>();
        private final List<SourceMetricMigrationError> errors;

        private DiscoveredCatalog(List<SourceMetricMigrationError> errors) {
            this.errors = errors;
        }

        private List<DiscoveredRef> forProduct(String productAlias) {
            String alias = trimToNull(productAlias);
            if (alias == null) {
                return List.of();
            }
            String cacheKey = normalize(alias);
            List<DiscoveredRef> cached = byProduct.get(cacheKey);
            if (cached != null) {
                return cached;
            }
            if (failedProducts.contains(cacheKey)) {
                return List.of();
            }
            try {
                List<DiscoveredRef> refs = new ArrayList<>();
                for (DiscoveredInterfaceSummary productInterface
                        : nullSafe(productServiceClient.listDiscoveredInterfaces(alias))) {
                    String externalId = trimToNull(productInterface.getExternalId());
                    if (productInterface.getId() == null || externalId == null) {
                        continue;
                    }
                    refs.add(new DiscoveredRef(productInterface.getId(), externalId,
                            trimToNull(productInterface.getName())));
                }
                byProduct.put(cacheKey, refs);
                log.info("fdm-products discovered interfaces loaded: product={}, source={}, interfaces={}",
                        alias, ProductServiceClient.DISCOVERED_INTERFACE_SOURCE, refs.size());
                return refs;
            } catch (Exception e) {
                failedProducts.add(cacheKey);
                log.warn("Source metric migration: discovered interface lookup failed for product={}", alias, e);
                addError(errors, STAGE_INTERFACE_LOOKUP, ENTITY_DISCOVERED_INTERFACE, null, null,
                        "Failed to fetch discovered interfaces for product=" + alias + ": " + e.getMessage(), e);
                return List.of();
            }
        }

        private boolean failed(String productAlias) {
            String alias = trimToNull(productAlias);
            return alias != null && failedProducts.contains(normalize(alias));
        }

        private int catalogSize() {
            return byProduct.values().stream().mapToInt(List::size).sum();
        }

        private int productsLookedUp() {
            return byProduct.size();
        }
    }

    /**
     * Фолбэк-резолв цели среди discovered-интерфейсов продукта (SFDM-4402).
     *
     * <p>Интерфейс: {@code external_id} discovered-интерфейса совпадает с остатком EA-alias после
     * продукта ({@code <interface_code>.<container_code>}) — то есть и при неразрешённом container code
     * в curated-каталоге. Контейнер: ссылка наследуется всем discovered-интерфейсам продукта, у которых
     * контейнерная часть {@code external_id} (всё после первой точки) равна коду контейнера.
     *
     * <p>GUID-only объекты EA и элементы без разрешённого продукта не матчатся: {@code external_id}
     * discovered-интерфейса — составной код, а не GUID.
     */
    private List<TargetRef> resolveDiscoveredTargets(Candidate candidate, DiscoveredCatalog catalog) {
        SourceMetricKey key = candidate.key();
        String productAlias = trimToNull(key.productAlias());
        if (productAlias == null) {
            return List.of();
        }
        if (!ENTITY_INTERFACE.equals(candidate.level()) && !ENTITY_CONTAINER.equals(candidate.level())) {
            return List.of();
        }
        List<DiscoveredRef> scoped = catalog.forProduct(productAlias);
        if (scoped.isEmpty()) {
            return List.of();
        }
        if (ENTITY_INTERFACE.equals(candidate.level())) {
            String expected = interfaceExternalId(key);
            if (expected == null) {
                return List.of();
            }
            return scoped.stream()
                    .filter(ref -> normalizedEquals(ref.externalId(), expected))
                    .map(ref -> discoveredTarget(ref, productAlias))
                    .toList();
        }
        if (ENTITY_CONTAINER.equals(candidate.level())) {
            String containerCode = trimToNull(key.entityCode()) != null
                    ? key.entityCode() : trimToNull(key.rawSuffix());
            if (containerCode == null) {
                return List.of();
            }
            return scoped.stream()
                    .filter(ref -> normalizedEquals(discoveredContainerOf(ref.externalId()), containerCode))
                    .sorted(Comparator.comparing((DiscoveredRef ref) -> normalize(ref.externalId())))
                    .map(ref -> discoveredTarget(ref, productAlias))
                    .toList();
        }
        return List.of();
    }

    private String interfaceExternalId(SourceMetricKey key) {
        String rawSuffix = trimToNull(key.rawSuffix());
        if (rawSuffix != null) {
            return rawSuffix;
        }
        String entityCode = trimToNull(key.entityCode());
        String containerCode = trimToNull(key.containerCode());
        if (entityCode == null || containerCode == null) {
            return null;
        }
        return entityCode + "." + containerCode;
    }

    private TargetRef discoveredTarget(DiscoveredRef ref, String productAlias) {
        return new TargetRef(ENTITY_DISCOVERED_INTERFACE, ref.id(), ref.externalId(), productAlias,
                discoveredContainerOf(ref.externalId()));
    }

    private static String discoveredContainerOf(String externalId) {
        String value = trimToNull(externalId);
        if (value == null) {
            return null;
        }
        int dot = value.indexOf('.');
        if (dot < 0 || dot == value.length() - 1) {
            return null;
        }
        return value.substring(dot + 1);
    }

    private void addCurrentTargets(SourceMetricDto current, Map<TargetKey, List<TargetRef>> catalog) {
        for (ProductMetricDto product : nullSafe(current.getProducts())) {
            if (product.getId() != null && product.getAlias() != null) {
                addTarget(catalog, key(ENTITY_PRODUCT, product.getAlias()),
                        new TargetRef(ENTITY_PRODUCT, product.getId(), product.getAlias(),
                                product.getAlias(), null));
            }
        }
        for (ContainerMetricDto container : nullSafe(current.getContainers())) {
            if (container.getId() != null && container.getCode() != null) {
                addTarget(catalog, key(ENTITY_CONTAINER, container.getCode()),
                        new TargetRef(ENTITY_CONTAINER, container.getId(), container.getCode(),
                                null, container.getCode()));
            }
        }
        for (InterfaceMetricDto anInterface : nullSafe(current.getInterfaces())) {
            if (anInterface.getId() != null && anInterface.getCode() != null) {
                addTarget(catalog, key(ENTITY_INTERFACE, anInterface.getCode()),
                        new TargetRef(ENTITY_INTERFACE, anInterface.getId(), anInterface.getCode(),
                                null, null));
            }
        }
    }

    private List<TargetRef> findCrossLevelContainers(Candidate candidate, SourceMetricDto current) {
        String url = trimToNull(candidate.row().getApiMetricTemplate());
        if (url == null) {
            return List.of();
        }
        List<TargetRef> result = new ArrayList<>();
        for (ContainerMetricDto container : nullSafe(current.getContainers())) {
            if (container.getId() != null && container.getCode() != null
                    && url.equals(trimToNull(container.getSourceMetric()))) {
                result.add(new TargetRef(ENTITY_CONTAINER, container.getId(),
                        container.getCode(), null, container.getCode()));
            }
        }
        return result;
    }

    private List<String> contextProducts(SourceMetricRow row, Map<String, String> productAliases) {
        if (row == null || productAliases.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> products = new LinkedHashSet<>();
        addContextProduct(products, productAliases, row.getContextComponentAlias());
        addContextProduct(products, productAliases, row.getContextComponentName());
        addContextProduct(products, productAliases, row.getContextPackageName());
        addContextProduct(products, productAliases, row.getContextParentPackageName());
        for (String token : urlTokens(row.getApiMetricTemplate())) {
            String product = productAliases.get(token);
            if (product != null) {
                products.add(product);
            }
        }
        return List.copyOf(products);
    }

    private void addContextProduct(Set<String> products, Map<String, String> productAliases, String field) {
        String value = trimToNull(field);
        if (value == null) {
            return;
        }
        String exact = productAliases.get(normalize(value));
        if (exact != null) {
            products.add(exact);
            return;
        }
        for (String token : tokenize(value)) {
            String product = productAliases.get(token);
            if (product != null) {
                products.add(product);
                return;
            }
        }
    }

    private List<TargetRef> findContextContainers(Candidate candidate,
                                                  List<String> contextProducts,
                                                  List<ContainerRef> containers) {
        if (contextProducts.isEmpty() || containers.isEmpty()) {
            return List.of();
        }
        Set<String> contextTokens = contextTokens(candidate.row());
        for (String product : contextProducts) {
            List<TargetRef> matched = containers.stream()
                    .filter(container -> normalizedEquals(container.productAlias(), product))
                    .filter(container -> sharesToken(contextTokens, container.code(), container.name()))
                    .map(container -> new TargetRef(ENTITY_CONTAINER, container.id(), container.code(),
                            container.productAlias(), container.code()))
                    .toList();
            if (!matched.isEmpty()) {
                return matched;
            }
        }
        return List.of();
    }

    private List<TargetRef> findUrlContainers(Candidate candidate,
                                              List<String> contextProducts,
                                              List<ContainerRef> containers) {
        Set<String> tokens = urlTokens(candidate.row().getApiMetricTemplate());
        if (tokens.isEmpty() || containers.isEmpty()) {
            return List.of();
        }
        List<ContainerRef> scored = containers.stream()
                .filter(container -> sharedTokenCount(tokens, container.code(), container.name()) >= 2)
                .sorted(Comparator.comparingInt(
                        (ContainerRef container) -> sharedTokenCount(tokens, container.code(), container.name()))
                        .reversed())
                .toList();
        if (scored.isEmpty()) {
            return List.of();
        }
        List<ContainerRef> scoped = scored.stream()
                .filter(container -> contextProducts.stream()
                        .anyMatch(product -> normalizedEquals(container.productAlias(), product)))
                .toList();
        List<ContainerRef> selected = scoped.isEmpty() ? scored : scoped;
        return selected.stream()
                .map(container -> new TargetRef(ENTITY_CONTAINER, container.id(), container.code(),
                        container.productAlias(), container.code()))
                .toList();
    }

    private Set<String> contextTokens(SourceMetricRow row) {
        LinkedHashSet<String> tokens = new LinkedHashSet<>();
        addTokens(tokens, row.getContextComponentAlias());
        addTokens(tokens, row.getContextComponentName());
        addTokens(tokens, row.getContextPackageName());
        addTokens(tokens, row.getContextParentPackageName());
        return tokens;
    }

    private Set<String> urlTokens(String url) {
        LinkedHashSet<String> tokens = new LinkedHashSet<>();
        String value = trimToNull(url);
        if (value == null) {
            return tokens;
        }
        try {
            URI uri = URI.create(value);
            addTokens(tokens, uri.getHost());
            addTokens(tokens, uri.getPath());
            addTokens(tokens, uri.getQuery());
        } catch (Exception e) {
            addTokens(tokens, value);
        }
        return tokens;
    }

    private void addTokens(Set<String> tokens, String value) {
        String normalized = trimToNull(value);
        if (normalized == null) {
            return;
        }
        for (String token : TOKEN_SPLIT.split(normalized.toLowerCase(Locale.ROOT))) {
            if (token.length() >= 3 && !URL_STOP_WORDS.contains(token)) {
                tokens.add(token);
            }
        }
    }

    private List<String> tokenize(String value) {
        String normalized = trimToNull(value);
        if (normalized == null) {
            return List.of();
        }
        return Arrays.stream(TOKEN_SPLIT.split(normalized.toLowerCase(Locale.ROOT)))
                .filter(token -> token.length() >= 3 && !URL_STOP_WORDS.contains(token))
                .toList();
    }

    private boolean sharesToken(Set<String> tokens, String code, String name) {
        Set<String> target = new LinkedHashSet<>();
        addTokens(target, code);
        addTokens(target, name);
        for (String token : tokens) {
            if (target.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private int sharedTokenCount(Set<String> tokens, String code, String name) {
        Set<String> target = new LinkedHashSet<>();
        addTokens(target, code);
        addTokens(target, name);
        int shared = 0;
        for (String token : tokens) {
            if (target.stream().anyMatch(candidate -> candidate.equals(token)
                    || candidate.startsWith(token) || token.startsWith(candidate))) {
                shared++;
            }
        }
        return shared;
    }

    private List<PlannedAction> planActions(Map<TargetIdentity, List<Candidate>> candidatesByTarget,
                                            Map<TargetIdentity, TargetRef> targetsById,
                                            Map<TargetKey, CurrentValue> currentByKey,
                                            List<SourceMetricMigrationItem> items) {
        List<PlannedAction> actions = new ArrayList<>();

        for (Map.Entry<TargetIdentity, List<Candidate>> entry : candidatesByTarget.entrySet()) {
            TargetIdentity identity = entry.getKey();
            List<Candidate> group = entry.getValue();
            TargetRef target = targetsById.get(identity);
            TargetKey key = targetKey(target);

            Set<String> urls = group.stream()
                    .map(candidate -> candidate.row().getApiMetricTemplate().trim())
                    .collect(Collectors.toCollection(LinkedHashSet::new));

            if (urls.size() > 1) {
                String reason = "multiple EA objects for one fdm-products entity with different URLs: " + urls;
                for (Candidate candidate : group) {
                    items.add(rowItem(candidate.row(), key.level(),
                            SourceMetricMigrationStatus.SKIP_CONFLICT, reason));
                }
                continue;
            }

            Candidate primary = group.get(0);
            String newValue = primary.row().getApiMetricTemplate().trim();
            CurrentValue currentValue = currentByKey.get(key);
            String oldValue = currentValue != null ? currentValue.sourceMetric() : null;

            SourceMetricMigrationStatus status;
            if (trimToNull(oldValue) == null) {
                status = SourceMetricMigrationStatus.CREATE;
            } else if (oldValue.trim().equals(newValue)) {
                status = SourceMetricMigrationStatus.UNCHANGED;
            } else {
                status = SourceMetricMigrationStatus.OVERWRITE;
            }

            actions.add(new PlannedAction(primary, target, status, oldValue, newValue));

            for (int i = 1; i < group.size(); i++) {
                items.add(rowItem(group.get(i).row(), key.level(),
                        SourceMetricMigrationStatus.SKIP_DUPLICATE,
                        "duplicate EA object for the same target, primary object_id="
                                + primary.row().getObjectId()));
            }
        }
        return actions;
    }

    private List<AppliedWrite> applyActions(List<PlannedAction> actions,
                                            List<SourceMetricMigrationItem> items,
                                            List<SourceMetricMigrationError> errors) {
        List<AppliedWrite> appliedWrites = new ArrayList<>();

        for (PlannedAction action : actions) {
            if (action.status() == SourceMetricMigrationStatus.UNCHANGED) {
                items.add(actionItem(action, SourceMetricMigrationStatus.UNCHANGED,
                        SourceMetricMigrationOutcome.SUCCESS, false, true, null));
                continue;
            }
            try {
                sourceMetricClient.updateSourceMetric(action.target().entityType(), action.target().id(),
                        action.newValue());
                SourceMetricMigrationItem migrationItem = actionItem(action, action.status(),
                        SourceMetricMigrationOutcome.SUCCESS, true, null, null);
                items.add(migrationItem);
                appliedWrites.add(new AppliedWrite(action, migrationItem));
                log.info("Source metric migrated: level={}, uid={}, targetId={}, url={}",
                        action.candidate().level(), action.candidate().uid(),
                        action.target().id(), action.newValue());
            } catch (Exception e) {
                log.warn("Source metric migration: write failed for entityType={} id={} uid={}",
                        action.target().entityType(), action.target().id(), action.candidate().uid(), e);
                addError(errors, STAGE_WRITE, action.target().entityType(), action.candidate().uid(),
                        action.target().id(), "Failed to update source_metric: " + e.getMessage(), e);
                items.add(actionItem(action, SourceMetricMigrationStatus.WRITE_FAILED,
                        SourceMetricMigrationOutcome.FAILED, false, null,
                        "write failed: " + e.getMessage()));
            }
        }
        return appliedWrites;
    }

    private String reconcile(List<AppliedWrite> appliedWrites, List<SourceMetricMigrationError> errors) {
        try {
            SourceMetricDto after = sourceMetricClient.fetchAll();
            Map<TargetKey, CurrentValue> afterByKey = indexCurrent(after);
            int verifiedCount = 0;
            int mismatchCount = 0;

            for (AppliedWrite applied : appliedWrites) {
                TargetKey key = targetKey(applied.action().target());
                CurrentValue currentValue = afterByKey.get(key);
                String actual = currentValue != null ? trimToNull(currentValue.sourceMetric()) : null;
                boolean verified = Objects.equals(applied.action().newValue(), actual);
                applied.item().setVerified(verified);
                if (verified) {
                    applied.item().setOutcome(SourceMetricMigrationOutcome.SUCCESS.name());
                    applied.item().setSuccess(true);
                    verifiedCount++;
                } else {
                    mismatchCount++;
                    applied.item().setOutcome(SourceMetricMigrationOutcome.FAILED.name());
                    applied.item().setSuccess(false);
                    applied.item().setReason("verification failed: expected=" + applied.action().newValue()
                            + ", actual=" + actual);
                    log.warn("Source metric migration: verification failed for level={} uid={} targetId={}",
                            applied.action().candidate().level(), applied.action().candidate().uid(),
                            applied.action().target().id());
                }
            }
            log.info("Source metric reconciliation completed: verified={}, mismatch={}",
                    verifiedCount, mismatchCount);
            return null;
        } catch (Exception e) {
            log.warn("Source metric migration: reconciliation failed", e);
            addError(errors, STAGE_RECONCILE, null, null, null,
                    "Failed to reconcile source_metric after write: " + e.getMessage(), e);
            for (AppliedWrite applied : appliedWrites) {
                applied.item().setVerified(false);
                applied.item().setOutcome(SourceMetricMigrationOutcome.UNVERIFIED.name());
                applied.item().setSuccess(false);
                applied.item().setReason("reconciliation failed: " + e.getMessage());
            }
            return e.getMessage();
        }
    }

    private void addTarget(Map<TargetKey, List<TargetRef>> catalog, TargetKey key, TargetRef target) {
        List<TargetRef> targets = catalog.computeIfAbsent(key, ignored -> new ArrayList<>());
        for (int i = 0; i < targets.size(); i++) {
            TargetRef existing = targets.get(i);
            if (Objects.equals(existing.id(), target.id())) {
                if (existing.productAlias() == null && target.productAlias() != null
                        || existing.containerCode() == null && target.containerCode() != null) {
                    targets.set(i, target);
                }
                return;
            }
        }
        targets.add(target);
    }

    private Map<TargetKey, CurrentValue> indexCurrent(SourceMetricDto sourceMetric) {
        Map<TargetKey, CurrentValue> result = new LinkedHashMap<>();
        for (ProductMetricDto product : nullSafe(sourceMetric.getProducts())) {
            if (product.getId() != null && product.getAlias() != null && product.getSourceMetric() != null) {
                result.put(key(ENTITY_PRODUCT, product.getAlias()),
                        new CurrentValue(product.getId(), product.getAlias(), product.getSourceMetric()));
            }
        }
        for (ContainerMetricDto container : nullSafe(sourceMetric.getContainers())) {
            if (container.getId() != null && container.getCode() != null && container.getSourceMetric() != null) {
                result.put(key(ENTITY_CONTAINER, container.getCode()),
                        new CurrentValue(container.getId(), container.getCode(), container.getSourceMetric()));
            }
        }
        for (InterfaceMetricDto anInterface : nullSafe(sourceMetric.getInterfaces())) {
            if (anInterface.getId() != null && anInterface.getCode() != null
                    && anInterface.getSourceMetric() != null) {
                result.put(key(ENTITY_INTERFACE, anInterface.getCode()),
                        new CurrentValue(anInterface.getId(), anInterface.getCode(), anInterface.getSourceMetric()));
            }
        }
        for (DiscoveredInterfaceMetricDto discovered : nullSafe(sourceMetric.getDiscoveredInterfaces())) {
            String externalId = trimToNull(discovered.getExternalId());
            if (discovered.getId() != null && externalId != null && discovered.getSourceMetric() != null) {
                result.put(key(ENTITY_DISCOVERED_INTERFACE, discoveredIdKey(discovered.getId())),
                        new CurrentValue(discovered.getId(), externalId, discovered.getSourceMetric()));
            }
        }
        return result;
    }

    private SourceMetricSnapshot buildSnapshot(SourceMetricDto sourceMetric, String takenAt) {
        List<SourceMetricSnapshotEntry> values = new ArrayList<>();
        for (ProductMetricDto product : nullSafe(sourceMetric.getProducts())) {
            if (product.getId() != null && product.getSourceMetric() != null) {
                values.add(new SourceMetricSnapshotEntry(ENTITY_PRODUCT, product.getId(),
                        product.getAlias(), product.getSourceMetric()));
            }
        }
        for (ContainerMetricDto container : nullSafe(sourceMetric.getContainers())) {
            if (container.getId() != null && container.getSourceMetric() != null) {
                values.add(new SourceMetricSnapshotEntry(ENTITY_CONTAINER, container.getId(),
                        container.getCode(), container.getSourceMetric()));
            }
        }
        for (InterfaceMetricDto anInterface : nullSafe(sourceMetric.getInterfaces())) {
            if (anInterface.getId() != null && anInterface.getSourceMetric() != null) {
                values.add(new SourceMetricSnapshotEntry(ENTITY_INTERFACE, anInterface.getId(),
                        anInterface.getCode(), anInterface.getSourceMetric()));
            }
        }
        for (DiscoveredInterfaceMetricDto discovered : nullSafe(sourceMetric.getDiscoveredInterfaces())) {
            String externalId = trimToNull(discovered.getExternalId());
            if (discovered.getId() != null && externalId != null && discovered.getSourceMetric() != null) {
                values.add(new SourceMetricSnapshotEntry(ENTITY_DISCOVERED_INTERFACE, discovered.getId(),
                        externalId, discovered.getSourceMetric()));
            }
        }
        return SourceMetricSnapshot.builder().takenAt(takenAt).values(values).build();
    }

    private SourceMetricMigrationReport finalizeReport(boolean dryRun,
                                                       String startedAt,
                                                       int totalEaObjects,
                                                       List<SourceMetricMigrationItem> items,
                                                       List<SourceMetricMigrationError> errors,
                                                       boolean currentStateAvailable,
                                                       boolean snapshotCreated,
                                                       int discoveredCatalogSize,
                                                       int discoveredProducts,
                                                       ReportFiles files,
                                                       String reconciliationError) {
        items.sort(Comparator.comparing(SourceMetricMigrationItem::getEaObjectId,
                Comparator.nullsLast(Long::compareTo)));

        if (files != null) {
            writeCsv(items, files.csvPath(), errors);
        }

        SourceMetricMigrationReport report = SourceMetricMigrationReport.builder()
                .dryRun(dryRun)
                .successful(isSuccessful(errors, items))
                .currentStateAvailable(currentStateAvailable)
                .startedAt(startedAt)
                .completedAt(Instant.now().toString())
                .summary(buildSummary(totalEaObjects, items, errors, discoveredCatalogSize, discoveredProducts))
                .items(items)
                .errors(errors)
                .snapshotPath(snapshotCreated && files != null ? files.snapshotPath().toString() : null)
                .reportPath(files != null ? files.reportPath().toString() : null)
                .csvPath(files != null ? files.csvPath().toString() : null)
                .reconciliationError(reconciliationError)
                .build();

        if (files != null) {
            writeReport(report, files.reportPath(), errors);
        }

        report.setSummary(buildSummary(totalEaObjects, items, errors, discoveredCatalogSize, discoveredProducts));
        report.setSuccessful(isSuccessful(errors, items));

        log.info("Source metric migration finished: dryRun={}, successful={}, summary={}, errors={}",
                dryRun, report.isSuccessful(), report.getSummary(), errors.size());
        return report;
    }

    private SourceMetricMigrationItem crossLevelItem(Candidate candidate,
                                                     TargetRef container,
                                                     String reason) {
        return SourceMetricMigrationItem.builder()
                .eaObjectId(candidate.row().getObjectId())
                .eaGuid(candidate.row().getEaGuid())
                .eaName(candidate.row().getName())
                .level(candidate.level())
                .uid(candidate.row().getUid())
                .url(candidate.row().getApiMetricTemplate())
                .targetId(container.id())
                .status(SourceMetricMigrationStatus.SKIP_CROSS_LEVEL.name())
                .outcome(SourceMetricMigrationOutcome.SKIPPED.name())
                .success(false)
                .applied(false)
                .reason(reason)
                .build();
    }

    private SourceMetricMigrationItem crossLevelItem(Candidate candidate,
                                                     List<TargetRef> containers,
                                                     String reason) {
        return crossLevelItem(candidate, containers.get(0), reason);
    }

    private SourceMetricMigrationItem rowItem(SourceMetricRow row, String level,
                                              SourceMetricMigrationStatus status, String reason) {
        return SourceMetricMigrationItem.builder()
                .eaObjectId(row.getObjectId())
                .eaGuid(row.getEaGuid())
                .eaName(row.getName())
                .level(level)
                .uid(row.getUid())
                .url(row.getApiMetricTemplate())
                .status(status.name())
                .outcome(SourceMetricMigrationOutcome.SKIPPED.name())
                .success(false)
                .applied(false)
                .reason(reason)
                .build();
    }

    private SourceMetricMigrationItem dryRunItem(PlannedAction action) {
        if (action.status() == SourceMetricMigrationStatus.UNCHANGED) {
            return actionItem(action, SourceMetricMigrationStatus.UNCHANGED,
                    SourceMetricMigrationOutcome.SUCCESS, false, true, null);
        }
        return actionItem(action, action.status(), SourceMetricMigrationOutcome.PLANNED,
                false, null, null);
    }

    private SourceMetricMigrationItem actionItem(PlannedAction action,
                                                 SourceMetricMigrationStatus status,
                                                 SourceMetricMigrationOutcome outcome,
                                                 boolean applied,
                                                 Boolean verified,
                                                 String reason) {
        return SourceMetricMigrationItem.builder()
                .eaObjectId(action.candidate().row().getObjectId())
                .eaGuid(action.candidate().row().getEaGuid())
                .eaName(action.candidate().row().getName())
                .level(action.candidate().level())
                .uid(action.candidate().uid())
                .url(action.newValue())
                .targetId(action.target().id())
                .targetType(targetType(action.target()))
                .oldValue(action.oldValue())
                .newValue(action.newValue())
                .status(status.name())
                .outcome(outcome.name())
                .success(outcome == SourceMetricMigrationOutcome.SUCCESS)
                .applied(applied)
                .verified(verified)
                .reason(reason)
                .build();
    }

    private static String targetType(TargetRef target) {
        return ENTITY_DISCOVERED_INTERFACE.equals(target.entityType()) ? ENTITY_DISCOVERED_INTERFACE : null;
    }

    private boolean isValidGrafanaUrl(String url) {
        String value = trimToNull(url);
        if (value == null) {
            return false;
        }
        try {
            URI uri = URI.create(value);
            if (!uri.isAbsolute()) {
                return false;
            }
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            return GRAFANA_DASHBOARD_PATTERN.matcher(value).find();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private ReportFiles resolveReportFiles(List<SourceMetricMigrationError> errors) {
        if (trimToNull(reportDir) == null) {
            addError(errors, STAGE_REPORT_DIR, null, null, null,
                    "staging.migration.source-metric.report-dir is empty", null);
            return null;
        }
        Path dir;
        try {
            dir = Path.of(reportDir);
            Files.createDirectories(dir);
        } catch (Exception e) {
            log.error("Source metric migration: failed to prepare report directory {}", reportDir, e);
            addError(errors, STAGE_REPORT_DIR, null, null, null,
                    "Failed to prepare report directory: " + e.getMessage(), e);
            return null;
        }

        String runId = LocalDateTime.now().format(RUN_ID_FORMAT) + "-"
                + UUID.randomUUID().toString().substring(0, 8);
        return new ReportFiles(
                dir.resolve("snapshot-" + runId + ".json"),
                dir.resolve("report-" + runId + ".json"),
                dir.resolve("report-" + runId + ".csv"));
    }

    private boolean writeSnapshot(SourceMetricSnapshot snapshot, Path path,
                                  List<SourceMetricMigrationError> errors) {
        try {
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), snapshot);
            log.info("Source metric snapshot written: path={}, values={}", path,
                    snapshot.getValues() != null ? snapshot.getValues().size() : 0);
            return true;
        } catch (Exception e) {
            log.error("Source metric migration: failed to write snapshot {}", path, e);
            addError(errors, STAGE_SNAPSHOT_WRITE, null, null, null,
                    "Failed to write source metric snapshot: " + path + " - " + e.getMessage(), e);
            return false;
        }
    }

    private void writeReport(SourceMetricMigrationReport report, Path path,
                             List<SourceMetricMigrationError> errors) {
        try {
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), report);
            log.info("Source metric migration report written: path={}", path);
        } catch (Exception e) {
            log.error("Source metric migration: failed to write report {}", path, e);
            addError(errors, STAGE_REPORT_WRITE, null, null, null,
                    "Failed to write migration report: " + path + " - " + e.getMessage(), e);
        }
    }

    private void writeCsv(List<SourceMetricMigrationItem> items, Path path,
                          List<SourceMetricMigrationError> errors) {
        String[] header = {"eaObjectId", "eaGuid", "eaName", "level", "uid", "url", "targetId", "targetType",
                "oldValue", "newValue", "status", "outcome", "success", "applied", "verified", "reason"};
        try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            writer.write(String.join(",", header));
            writer.newLine();
            for (SourceMetricMigrationItem item : items) {
                writer.write(String.join(",",
                        csv(item.getEaObjectId()),
                        csv(item.getEaGuid()),
                        csv(item.getEaName()),
                        csv(item.getLevel()),
                        csv(item.getUid()),
                        csv(item.getUrl()),
                        csv(item.getTargetId()),
                        csv(item.getTargetType()),
                        csv(item.getOldValue()),
                        csv(item.getNewValue()),
                        csv(item.getStatus()),
                        csv(item.getOutcome()),
                        csv(item.isSuccess()),
                        csv(item.isApplied()),
                        csv(item.getVerified()),
                        csv(item.getReason())));
                writer.newLine();
            }
            log.info("Source metric migration CSV written: path={}, rows={}", path, items.size());
        } catch (Exception e) {
            log.error("Source metric migration: failed to write CSV {}", path, e);
            addError(errors, STAGE_REPORT_WRITE, null, null, null,
                    "Failed to write migration CSV: " + path + " - " + e.getMessage(), e);
        }
    }

    private Map<String, Integer> buildSummary(int totalEaObjects,
                                              List<SourceMetricMigrationItem> items,
                                              List<SourceMetricMigrationError> errors,
                                              int discoveredCatalogSize,
                                              int discoveredProducts) {
        Map<String, Integer> summary = new LinkedHashMap<>();
        summary.put("totalEaObjects", totalEaObjects);
        summary.put("create", countStatus(items, SourceMetricMigrationStatus.CREATE));
        summary.put("overwrite", countStatus(items, SourceMetricMigrationStatus.OVERWRITE));
        summary.put("unchanged", countStatus(items, SourceMetricMigrationStatus.UNCHANGED));
        summary.put("skipUnsupportedLevel", countStatus(items, SourceMetricMigrationStatus.SKIP_UNSUPPORTED_LEVEL));
        summary.put("skipEntityNotFound", countStatus(items, SourceMetricMigrationStatus.SKIP_ENTITY_NOT_FOUND));
        summary.put("skipInvalidUrl", countStatus(items, SourceMetricMigrationStatus.SKIP_INVALID_URL));
        summary.put("skipConflict", countStatus(items, SourceMetricMigrationStatus.SKIP_CONFLICT));
        summary.put("skipDuplicate", countStatus(items, SourceMetricMigrationStatus.SKIP_DUPLICATE));
        summary.put("skipLookupFailed", countStatus(items, SourceMetricMigrationStatus.SKIP_LOOKUP_FAILED));
        summary.put("skipKeyUnresolved", countStatus(items, SourceMetricMigrationStatus.SKIP_KEY_UNRESOLVED));
        summary.put("skipCrossLevel", countStatus(items, SourceMetricMigrationStatus.SKIP_CROSS_LEVEL));
        summary.put("skipCurrentStateUnavailable",
                countStatus(items, SourceMetricMigrationStatus.SKIP_CURRENT_STATE_UNAVAILABLE));
        summary.put("skipSnapshotFailed", countStatus(items, SourceMetricMigrationStatus.SKIP_SNAPSHOT_FAILED));
        summary.put("writeFailed", countStatus(items, SourceMetricMigrationStatus.WRITE_FAILED));
        summary.put("discoveredCatalog", discoveredCatalogSize);
        summary.put("discoveredProducts", discoveredProducts);
        summary.put("targetDiscoveredInterface", countTargetType(items, ENTITY_DISCOVERED_INTERFACE));
        summary.put("createDiscoveredInterface",
                countTargetTypeStatus(items, ENTITY_DISCOVERED_INTERFACE, SourceMetricMigrationStatus.CREATE));
        summary.put("overwriteDiscoveredInterface",
                countTargetTypeStatus(items, ENTITY_DISCOVERED_INTERFACE, SourceMetricMigrationStatus.OVERWRITE));
        summary.put("unchangedDiscoveredInterface",
                countTargetTypeStatus(items, ENTITY_DISCOVERED_INTERFACE, SourceMetricMigrationStatus.UNCHANGED));
        summary.put("success", countOutcome(items, SourceMetricMigrationOutcome.SUCCESS));
        summary.put("failed", countOutcome(items, SourceMetricMigrationOutcome.FAILED));
        summary.put("skipped", countOutcome(items, SourceMetricMigrationOutcome.SKIPPED));
        summary.put("planned", countOutcome(items, SourceMetricMigrationOutcome.PLANNED));
        summary.put("unverified", countOutcome(items, SourceMetricMigrationOutcome.UNVERIFIED));
        summary.put("applied", (int) items.stream().filter(SourceMetricMigrationItem::isApplied).count());
        summary.put("verifyMismatch", (int) items.stream()
                .filter(item -> Boolean.FALSE.equals(item.getVerified())).count());
        summary.put("errors", errors.size());
        return summary;
    }

    private int countStatus(List<SourceMetricMigrationItem> items, SourceMetricMigrationStatus status) {
        return (int) items.stream().filter(item -> status.name().equals(item.getStatus())).count();
    }

    private int countOutcome(List<SourceMetricMigrationItem> items, SourceMetricMigrationOutcome outcome) {
        return (int) items.stream().filter(item -> outcome.name().equals(item.getOutcome())).count();
    }

    private int countTargetType(List<SourceMetricMigrationItem> items, String targetType) {
        return (int) items.stream().filter(item -> targetType.equals(item.getTargetType())).count();
    }

    private int countTargetTypeStatus(List<SourceMetricMigrationItem> items, String targetType,
                                      SourceMetricMigrationStatus status) {
        return (int) items.stream()
                .filter(item -> targetType.equals(item.getTargetType()) && status.name().equals(item.getStatus()))
                .count();
    }

    private boolean isSuccessful(List<SourceMetricMigrationError> errors,
                                 List<SourceMetricMigrationItem> items) {
        return errors.isEmpty() && items.stream().noneMatch(item ->
                SourceMetricMigrationOutcome.FAILED.name().equals(item.getOutcome())
                        || SourceMetricMigrationOutcome.UNVERIFIED.name().equals(item.getOutcome()));
    }

    private void addError(List<SourceMetricMigrationError> errors,
                          String stage,
                          String level,
                          String uid,
                          Long targetId,
                          String message,
                          Exception exception) {
        errors.add(SourceMetricMigrationError.builder()
                .stage(stage)
                .level(level)
                .uid(uid)
                .targetId(targetId)
                .message(message)
                .exception(exception != null ? exception.getClass().getName() : null)
                .build());
    }

    private String csv(Object value) {
        if (value == null) {
            return "";
        }
        String escaped = value.toString().replace("\"", "\"\"");
        return "\"" + escaped + "\"";
    }

    private String describeTargets(Collection<TargetRef> targets) {
        return targets.stream()
                .map(target -> target.id() + "(" + target.uid() + ")")
                .collect(Collectors.joining(", "));
    }

    private static boolean containsNormalized(Set<String> values, String value) {
        String normalized = normalize(value);
        return values.stream().map(SourceMetricMigrationService::normalize).anyMatch(normalized::equals);
    }

    private static boolean normalizedEquals(String left, String right) {
        return left != null && right != null && normalize(left).equals(normalize(right));
    }

    private static TargetKey key(String level, String uid) {
        return new TargetKey(level, normalize(uid));
    }

    /**
     * Ключ текущего значения для цели: для curated-сущностей — по {@code uid} ({@code alias}/{@code code}),
     * для discovered-интерфейса — по {@code id} (в разных продуктах {@code external_id} может совпадать).
     */
    private static TargetKey targetKey(TargetRef target) {
        if (ENTITY_DISCOVERED_INTERFACE.equals(target.entityType())) {
            return key(ENTITY_DISCOVERED_INTERFACE, discoveredIdKey(target.id()));
        }
        return key(target.entityType(), target.uid());
    }

    private static String discoveredIdKey(Long id) {
        return "id:" + id;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase();
    }

    private static boolean isNotFoundLookup(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            String message = current.getMessage();
            if (message != null) {
                String normalized = message.toLowerCase(Locale.ROOT);
                if (normalized.contains("404") || normalized.contains("not found")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static <T> List<T> nullSafe(List<T> list) {
        return list != null ? list : List.of();
    }

    private record TargetKey(String level, String uid) {
    }

    private record TargetIdentity(String entityType, Long id) {
    }

    private record ContainerRef(Long id, String code, String name, String productAlias) {
    }

    private record TargetRef(String entityType, Long id, String uid, String productAlias, String containerCode) {
    }

    private record DiscoveredRef(Long id, String externalId, String name) {
    }

    private record CurrentValue(Long id, String uid, String sourceMetric) {
    }

    private record Candidate(SourceMetricRow row, String level, String uid, SourceMetricKey key) {
        Candidate withKey(SourceMetricKey newKey) {
            return new Candidate(row, level, uid, newKey);
        }
    }

    private record PlannedAction(Candidate candidate, TargetRef target,
                                 SourceMetricMigrationStatus status, String oldValue, String newValue) {
    }

    private record AppliedWrite(PlannedAction action, SourceMetricMigrationItem item) {
    }

    private record ReportFiles(Path snapshotPath, Path reportPath, Path csvPath) {
    }
}
