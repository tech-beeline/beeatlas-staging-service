/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.client;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Публикация архитектуры продукта в fdm-products: дерево контейнеров ветки и связи с технологиями.
 * Заголовки и RestTemplate — как у {@link E2eProductsClient}; отдельной авторизации нет.
 */
@Slf4j
@Component
public class ArchitectureProductsClient {

    public record RelationsPublishResult(int statusCode, JsonNode body) {}

    @Getter
    public static class FdmProductsClientException extends IllegalStateException {
        private final Integer statusCode;
        private final String responseBody;

        public FdmProductsClientException(String message, Integer statusCode, String responseBody, Throwable cause) {
            super(message, cause);
            this.statusCode = statusCode;
            this.responseBody = responseBody;
        }
    }

    private final RestTemplate restTemplate;
    private final String baseUrl;
    private final int retryCount;
    private final long retryDelayMs;

    public ArchitectureProductsClient(RestTemplate restTemplate,
            @Value("${integration.product-server-url}") String baseUrl,
            @Value("${integration.e2e-publish.retry-count:3}") int retryCount,
            @Value("${integration.e2e-publish.retry-delay-ms:1000}") long retryDelayMs) {
        this.restTemplate = restTemplate;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.retryCount = retryCount;
        this.retryDelayMs = retryDelayMs;
    }

    /**
     * PUT /api/v1/product/{code}/relations?branch={branch}&source=pipeline.
     * 200 и 207 возвращаются вызывающему; 4xx пробрасывается сразу, 5xx и обрыв соединения повторяются.
     */
    public RelationsPublishResult putProductRelations(String productCode, String branch, Object containers) {
        URI url = UriComponentsBuilder.fromHttpUrl(baseUrl)
                .path("/api/v1/product/{code}/relations")
                .queryParam("branch", branch)
                .queryParam("source", "pipeline")
                .encode(StandardCharsets.UTF_8)
                .buildAndExpand(productCode)
                .toUri();
        return execute("PUT relations product=" + productCode, () -> {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            ResponseEntity<JsonNode> response = restTemplate.exchange(url, HttpMethod.PUT,
                    new HttpEntity<>(containers, headers), JsonNode.class);
            log.info("Published relations for product={} branch={}: status={}",
                    productCode, branch, response.getStatusCode().value());
            return new RelationsPublishResult(response.getStatusCode().value(), response.getBody());
        });
    }

    /**
     * POST /api/v1/product-tech-relation/{techId} с телом {"cmdb_code": …}.
     * Существующая связь отвечает 200 и второй строки не создаёт.
     */
    public void postProductTechRelation(long techId, String cmdbCode) {
        String url = baseUrl + "/api/v1/product-tech-relation/" + techId;
        execute("POST product-tech-relation techId=" + techId, () -> {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            restTemplate.exchange(url, HttpMethod.POST,
                    new HttpEntity<>(Map.of("cmdb_code", cmdbCode), headers), Void.class);
            return null;
        });
    }

    private <T> T execute(String what, java.util.function.Supplier<T> call) {
        int attempt = 0;
        while (true) {
            attempt++;
            try {
                return call.get();
            } catch (HttpClientErrorException e) {
                throw new FdmProductsClientException("fdm-products отклонил " + what
                        + ": status=" + e.getStatusCode().value() + " body=" + e.getResponseBodyAsString(),
                        e.getStatusCode().value(), e.getResponseBodyAsString(), e);
            } catch (HttpServerErrorException | ResourceAccessException e) {
                if (attempt > retryCount) {
                    Integer status = e instanceof HttpServerErrorException httpError
                            ? httpError.getStatusCode().value() : null;
                    String body = e instanceof HttpServerErrorException httpError
                            ? httpError.getResponseBodyAsString() : null;
                    throw new FdmProductsClientException("fdm-products недоступен после " + retryCount
                            + " повторов: " + what + " Last exception:\n" + e.getMessage(), status, body, e);
                }
                log.warn("fdm-products call failed: {} (attempt {}/{}), retrying in {}ms: {}",
                        what, attempt, retryCount, retryDelayMs, e.getMessage());
                sleep(retryDelayMs);
            }
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while retrying fdm-products call", e);
        }
    }
}
