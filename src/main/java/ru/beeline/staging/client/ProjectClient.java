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
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertRequest;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertResponse;

import java.util.Optional;

@Slf4j
@Component
public class ProjectClient {

    private final RestTemplate restTemplate;
    private final String baseUrl;

    public ProjectClient(RestTemplate restTemplate, @Value("${integration.project-server-url:}") String baseUrl) {
        this.restTemplate = restTemplate;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    public ProjectUseCaseUpsertResponse upsertUseCase(int projectId, String branch,
                                                      ProjectUseCaseUpsertRequest request) {
        String url = UriComponentsBuilder.fromHttpUrl(baseUrl + "/api/v1/project/" + projectId + "/use-case")
                .queryParamIfPresent("branch", Optional.ofNullable(branch))
                .toUriString();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        try {
            ProjectUseCaseUpsertResponse response = restTemplate.exchange(url, HttpMethod.PUT,
                    new HttpEntity<>(request, headers), ProjectUseCaseUpsertResponse.class).getBody();
            log.info("Published use case to project-backend: projectId={} branch={} response={}",
                    projectId, branch, response);
            return response;
        } catch (HttpStatusCodeException e) {
            throw new IllegalStateException("project-backend отклонил публикацию use case: projectId=" + projectId
                    + " url=" + url + " status=" + e.getStatusCode() + " body=" + e.getResponseBodyAsString(), e);
        } catch (ResourceAccessException e) {
            throw new IllegalStateException("project-backend недоступен: projectId=" + projectId + " url=" + url
                    + " — " + e.getMessage(), e);
        }
    }
}
