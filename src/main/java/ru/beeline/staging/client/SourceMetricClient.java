/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Repository;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import ru.beeline.staging.product.dto.SourceMetricDto;

import java.util.Map;

@Slf4j
@Repository
public class SourceMetricClient {

    private static final String SOURCE_METRIC_PATH = "/api/v1/source-metric";

    private final RestTemplate restTemplate;
    private final String baseUrl;

    public SourceMetricClient(RestTemplate restTemplate,
                              @Value("${integration.product-server-url}") String baseUrl) {
        this.restTemplate = restTemplate;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    public SourceMetricDto fetchAll() {
        String url = baseUrl + SOURCE_METRIC_PATH;
        log.info("Fetching source metrics from fdm-products: url={}", url);
        try {
            SourceMetricDto response = restTemplate.getForObject(url, SourceMetricDto.class);
            return response != null ? response : new SourceMetricDto();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to fetch source metrics from fdm-products: url=" + url
                    + " — " + e.getMessage(), e);
        }
    }

    public void updateSourceMetric(String entity, Long id, String sourceMetric) {
        String url = UriComponentsBuilder.fromHttpUrl(baseUrl + SOURCE_METRIC_PATH)
                .queryParam("entity", entity)
                .queryParam("id", id)
                .toUriString();
        log.info("Updating source metric in fdm-products: entity={} id={} url={}", entity, id, url);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        try {
            restTemplate.exchange(url, HttpMethod.PUT,
                    new HttpEntity<>(Map.of("sourceMetric", sourceMetric), headers), Void.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to update source metric in fdm-products: entity=" + entity
                    + " id=" + id + " url=" + url + " — " + e.getMessage(), e);
        }
    }
}
