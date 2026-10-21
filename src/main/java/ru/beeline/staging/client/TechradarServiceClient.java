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
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;

@Slf4j
@Component
public class TechradarServiceClient {

    public record TechEntry(long id, String label) {}

    private final RestTemplate restTemplate;
    private final String baseUrl;

    public TechradarServiceClient(RestTemplate restTemplate,
                                   @Value("${staging.techradar.base-url:}") String baseUrl) {
        this.restTemplate = restTemplate;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    /**
     * GET /api/v1/tech с заголовком user-roles=admin — каталог технологий техрадара (id, label).
     * Любая ошибка — {@link IllegalStateException}: вызывающий решает, ронять ли стадию.
     */
    public List<TechEntry> fetchAllTech() {
        if (baseUrl.isBlank()) {
            throw new IllegalStateException("Не задан staging.techradar.base-url (INTEGRATION_TECHRADAR_SERVER_URL)");
        }
        String url = baseUrl + "/api/v1/tech";
        log.info("Fetching techradar catalog: url={}", url);
        HttpHeaders headers = new HttpHeaders();
        headers.set("user-roles", "admin");
        try {
            JsonNode body = restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class)
                    .getBody();
            if (body == null || !body.isArray()) {
                throw new IllegalStateException("Ответ техрадара не является массивом: url=" + url);
            }
            List<TechEntry> result = new ArrayList<>();
            for (JsonNode item : body) {
                JsonNode id = item.path("id");
                String label = item.path("label").asText(null);
                if (id.canConvertToLong() && label != null && !label.isBlank()) {
                    result.add(new TechEntry(id.asLong(), label));
                }
            }
            return result;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Не удалось получить каталог техрадара: url=" + url
                    + " — " + e.getMessage(), e);
        }
    }
}
