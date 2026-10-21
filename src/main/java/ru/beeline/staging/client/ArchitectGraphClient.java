/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

@Slf4j
@Component
public class ArchitectGraphClient {

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final String baseUrl;

    public ArchitectGraphClient(RestTemplate restTemplate, ObjectMapper objectMapper,
                                 @Value("${staging.architect-graph.base-url:}") String baseUrl) {
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    /**
     * GET /api/v1/workspace/validate/{docId}. 200 — документ прошёл проверку графа.
     * Любой другой ответ — {@link IllegalStateException} с message из тела графа, если он есть.
     */
    public WorkspaceValidation validateWorkspace(long docId) {
        if (baseUrl.isBlank()) {
            throw new IllegalStateException(
                    "Не задан staging.architect-graph.base-url (INTEGRATION_ARCHITECT_GRAPH_SERVER_URL)");
        }
        String url = baseUrl + "/api/v1/workspace/validate/" + docId;
        log.info("Validating workspace via architect-graph-service: docId={} url={}", docId, url);
        try {
            WorkspaceValidation result = restTemplate.getForObject(url, WorkspaceValidation.class);
            if (result == null) {
                throw new IllegalStateException("Пустой ответ architect-graph-service: docId=" + docId);
            }
            return result;
        } catch (HttpStatusCodeException e) {
            throw new IllegalStateException(graphMessageOf(e, docId), e);
        } catch (RestClientException e) {
            throw new IllegalStateException("Ошибка вызова architect-graph-service: docId=" + docId
                    + " url=" + url + " — " + e.getMessage(), e);
        }
    }

    private String graphMessageOf(HttpStatusCodeException e, long docId) {
        String body = e.getResponseBodyAsString();
        try {
            JsonNode message = objectMapper.readTree(body).path("message");
            if (message.isTextual() && !message.asText().isBlank()) {
                return message.asText();
            }
        } catch (Exception ignored) {
            // тело не JSON — вернём статус и тело как есть
        }
        return "architect-graph-service ответил " + e.getStatusCode().value() + " на docId=" + docId
                + (body.isBlank() ? "" : ": " + body);
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class WorkspaceValidation {
        private Boolean valid;
        private String workspaceCmdb;
    }
}
