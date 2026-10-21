/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.client;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
public class CapabilityServiceClient {

    private static final String SOURCE_HEADER_VALUE = "structurizr";

    private final RestTemplate restTemplate;
    private final String baseUrl;
    private final int retryCount;
    private final long retryDelayMs;

    public CapabilityServiceClient(RestTemplate restTemplate,
            @Value("${staging.capability.base-url:}") String baseUrl,
            @Value("${integration.e2e-publish.retry-count:3}") int retryCount,
            @Value("${integration.e2e-publish.retry-delay-ms:1000}") long retryDelayMs) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.restTemplate = restTemplate;
        this.retryCount = retryCount;
        this.retryDelayMs = retryDelayMs;
    }

    /**
     * GET /api/v1/tech-capabilities/product/{id} → responsibility[].code.
     * Любая ошибка — {@link IllegalStateException}: вызывающий решает, ронять ли стадию.
     */
    public List<String> fetchResponsibilityCodes(String productId) {
        requireBaseUrl();
        String url = baseUrl + "/api/v1/tech-capabilities/product/" + productId;
        log.info("Fetching product responsibility from capability: url={}", url);
        try {
            JsonNode body = restTemplate.getForObject(url, JsonNode.class);
            if (body == null || !body.path("responsibility").isArray()) {
                throw new IllegalStateException("В ответе capability нет responsibility: url=" + url);
            }
            List<String> codes = new ArrayList<>();
            for (JsonNode item : body.get("responsibility")) {
                String code = item.path("code").asText(null);
                if (code != null && !code.isBlank()) {
                    codes.add(code);
                }
            }
            return codes;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Не удалось получить ответственность продукта из capability: url=" + url
                    + " — " + e.getMessage(), e);
        }
    }

    /**
     * PUT /api/v1/tech-capabilities с заголовком source=structurizr.
     * 5xx и обрыв соединения повторяются; 4xx пробрасывается сразу.
     */
    public void putTechCapability(Map<String, Object> body) {
        requireBaseUrl();
        String url = baseUrl + "/api/v1/tech-capabilities";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("source", SOURCE_HEADER_VALUE);
        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(body, headers);

        int attempt = 0;
        while (true) {
            attempt++;
            try {
                restTemplate.exchange(url, HttpMethod.PUT, entity, Void.class);
                return;
            } catch (HttpClientErrorException e) {
                throw new IllegalStateException("capability отклонил PUT tech-capabilities: code=" + body.get("code")
                        + " status=" + e.getStatusCode().value() + " body=" + e.getResponseBodyAsString(), e);
            } catch (HttpServerErrorException | ResourceAccessException e) {
                if (attempt > retryCount) {
                    throw new IllegalStateException("capability недоступен после " + retryCount
                            + " повторов: code=" + body.get("code") + " url=" + url
                            + " Last exception:\n" + e.getMessage(), e);
                }
                log.warn("capability call failed for code={} (attempt {}/{}), retrying in {}ms: {}",
                        body.get("code"), attempt, retryCount, retryDelayMs, e.getMessage());
                sleep(retryDelayMs);
            }
        }
    }

    private void requireBaseUrl() {
        if (baseUrl.isBlank()) {
            throw new IllegalStateException("Не задан staging.capability.base-url (INTEGRATION_CAPABILITY_SERVER_URL)");
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while retrying capability call", e);
        }
    }
}
