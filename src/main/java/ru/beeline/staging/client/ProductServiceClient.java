/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import ru.beeline.staging.product.dto.ContainerByCodeSummary;
import ru.beeline.staging.product.dto.ContainerWithInterfacesSummary;
import ru.beeline.staging.product.dto.DiscoveredInterfaceSummary;
import ru.beeline.staging.product.dto.OperationSearchResponse;
import ru.beeline.staging.product.dto.ProductAliasSummary;
import ru.beeline.staging.product.dto.ProductInterfaceSummary;
import ru.beeline.staging.product.dto.ProductSummary;
import ru.beeline.staging.product.dto.search.MatchedArchOperation;
import ru.beeline.staging.product.dto.search.OperationMatchCandidate;

import java.net.URI;
import java.util.List;
import java.util.Optional;

@Slf4j
@Repository
public class ProductServiceClient {

    /** Источник discovered-интерфейсов контура миграции source_metric — e2e-выгрузка из Sparx EA. */
    public static final String DISCOVERED_INTERFACE_SOURCE = "sparx";

    private final RestTemplate restTemplate;
    private final String baseUrl;

    public ProductServiceClient(RestTemplate restTemplate,
                                 @Value("${integration.product-server-url}") String baseUrl) {
        this.restTemplate = restTemplate;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    public List<ProductSummary> listProducts() {
        String url = baseUrl + "/api/v1/product/info";
        log.info("Fetching product list: url={}", url);
        try {
            ProductSummary[] products = restTemplate.getForObject(url, ProductSummary[].class);
            return products != null ? List.of(products) : List.of();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to fetch product list: url=" + url + " — " + e.getMessage(), e);
        }
    }

    public Optional<ProductSummary> getProductInfo(String alias) {
        String url = baseUrl + "/api/v1/product/" + alias + "/info";
        log.info("Fetching product info: alias={} url={}", alias, url);
        try {
            return Optional.ofNullable(restTemplate.getForObject(url, ProductSummary.class));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to fetch product info: alias=" + alias + " url=" + url + " — " + e.getMessage(), e);
        }
    }

    // URL собирается уже закодированным URI: строку RestTemplate кодирует ещё раз,
    // и мнемоника с пробелом уходит как "%2520" и не находится.
    public List<ProductAliasSummary> getByAliases(List<String> aliases) {
        if (aliases == null || aliases.isEmpty()) {
            return List.of();
        }
        URI url = UriComponentsBuilder.fromHttpUrl(baseUrl + "/api/v1/product/by-aliases")
                .queryParam("aliases", aliases)
                .build()
                .encode()
                .toUri();
        log.info("Fetching products by aliases: count={} url={}", aliases.size(), url);
        try {
            ProductAliasSummary[] products = restTemplate.getForObject(url, ProductAliasSummary[].class);
            return products != null ? List.of(products) : List.of();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to fetch products by aliases: url=" + url + " — " + e.getMessage(), e);
        }
    }

    public List<ContainerByCodeSummary> getContainersByCodes(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        URI url = UriComponentsBuilder.fromHttpUrl(baseUrl + "/api/v1/container/by-codes")
                .queryParam("codes", codes)
                .build()
                .encode()
                .toUri();
        log.info("Fetching containers by codes: count={} url={}", codes.size(), url);
        try {
            ContainerByCodeSummary[] containers = restTemplate.getForObject(url, ContainerByCodeSummary[].class);
            return containers != null ? List.of(containers) : List.of();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to fetch containers by codes: url=" + url + " — " + e.getMessage(), e);
        }
    }

    public List<ProductInterfaceSummary> listInterfacesByProduct(String alias) {
        String productAlias = alias == null ? "" : alias.trim();
        String url = UriComponentsBuilder.fromHttpUrl(baseUrl + "/api/v1/product/{alias}/interface/arch")
                .buildAndExpand(productAlias)
                .toUriString();
        log.info("Fetching product interfaces: alias={} url={}", productAlias, url);
        try {
            ProductInterfaceSummary[] interfaces = restTemplate.getForObject(url, ProductInterfaceSummary[].class);
            return interfaces != null ? List.of(interfaces) : List.of();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to fetch product interfaces: alias=" + productAlias
                    + " url=" + url + " - " + e.getMessage(), e);
        }
    }

    /**
     * Обнаруженные интерфейсы продукта указанного источника (по умолчанию — {@code sparx}).
     *
     * <p>Возвращает только интерфейсы без учёта {@code source_metric}, поэтому это единственный способ
     * найти цели миграции: {@code GET /api/v1/source-metric} отдаёт лишь уже заполненные значения.
     * Используется v2-эндпоинт: {@code discovered_interface.external_id} — текст (составной код Sparx),
     * v1 падает 400 при приведении к числу.
     */
    public List<DiscoveredInterfaceSummary> listDiscoveredInterfaces(String alias) {
        String productAlias = alias == null ? "" : alias.trim();
        String url = UriComponentsBuilder
                .fromHttpUrl(baseUrl + "/api/v2/product/{alias}/interface/" + DISCOVERED_INTERFACE_SOURCE)
                .buildAndExpand(productAlias)
                .toUriString();
        log.info("Fetching discovered product interfaces: alias={} url={}", productAlias, url);
        try {
            DiscoveredInterfaceSummary[] interfaces =
                    restTemplate.getForObject(url, DiscoveredInterfaceSummary[].class);
            return interfaces != null ? List.of(interfaces) : List.of();
        } catch (HttpClientErrorException.NotFound e) {
            log.warn("Discovered interface lookup: product={} is not found in fdm-products", productAlias);
            return List.of();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to fetch discovered product interfaces: alias=" + productAlias
                    + " url=" + url + " - " + e.getMessage(), e);
        }
    }

    public List<ContainerWithInterfacesSummary> listContainersByProduct(String alias) {
        String productAlias = alias == null ? "" : alias.trim();
        String url = UriComponentsBuilder.fromHttpUrl(baseUrl + "/api/v1/product/{alias}/container")
                .buildAndExpand(productAlias)
                .toUriString();
        log.info("Fetching product containers: alias={} url={}", productAlias, url);
        try {
            ContainerWithInterfacesSummary[] containers =
                    restTemplate.getForObject(url, ContainerWithInterfacesSummary[].class);
            return containers != null ? List.of(containers) : List.of();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to fetch product containers: alias=" + productAlias
                    + " url=" + url + " - " + e.getMessage(), e);
        }
    }

    public List<MatchedArchOperation> searchMatchedOperations(List<OperationMatchCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        String url = baseUrl + "/api/v1/operation/search-matched";
        log.info("Searching matched operations: candidates={} url={}", candidates.size(), url);
        try {
            MatchedArchOperation[] matched = restTemplate.postForObject(url, candidates, MatchedArchOperation[].class);
            return matched != null ? List.of(matched) : List.of();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to search matched operations: url=" + url
                    + " candidates=" + candidates.size() + " — " + e.getMessage(), e);
        }
    }

    public OperationSearchResponse searchOperation(String path, String type) {
        URI url = UriComponentsBuilder.fromHttpUrl(baseUrl + "/api/v1/operation")
                .queryParam("path", path)
                .queryParamIfPresent("type", Optional.ofNullable(type))
                .build()
                .encode()
                .toUri();
        log.info("Searching operation: path={} type={} url={}", path, type, url);
        try {
            OperationSearchResponse response = restTemplate.getForObject(url, OperationSearchResponse.class);
            return response != null ? response : new OperationSearchResponse();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to search operation: path=" + path + " url=" + url + " — " + e.getMessage(), e);
        }
    }
}
