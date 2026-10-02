package ru.beeline.staging.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertRequest;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertResponse;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProjectClientTest {

    private static final String BASE_URL = "http://project-backend/";

    private final RestTemplate restTemplate = mock(RestTemplate.class);
    private final ProjectClient client = new ProjectClient(restTemplate, BASE_URL);
    private final ProjectUseCaseUpsertRequest request = new ProjectUseCaseUpsertRequest(
            new ProjectUseCaseUpsertRequest.UseCase("15.UC-PAY", "Оплата заказа", null, "BI-12"), List.of(), List.of());

    @Test
    @DisplayName("PUT /api/v1/project/{projectId}/use-case с веткой в query, ответ project возвращается как есть")
    void putsTheUseCase() {
        ProjectUseCaseUpsertResponse response = new ProjectUseCaseUpsertResponse(77, "15.UC-PAY", 15, 5, "main");
        when(restTemplate.exchange(eq("http://project-backend/api/v1/project/15/use-case?branch=main"),
                eq(HttpMethod.PUT), any(HttpEntity.class), eq(ProjectUseCaseUpsertResponse.class)))
                .thenReturn(ResponseEntity.ok(response));

        assertThat(client.upsertUseCase(15, "main", request)).isEqualTo(response);
    }

    @Test
    @DisplayName("Ошибка project — исключение с кодом и телом ответа")
    void reportsProjectErrors() {
        when(restTemplate.exchange(anyString(), eq(HttpMethod.PUT), any(HttpEntity.class),
                eq(ProjectUseCaseUpsertResponse.class)))
                .thenThrow(HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "Bad Request", null,
                        "{\"errorMessage\":\"Поле name обязательно\"}".getBytes(StandardCharsets.UTF_8),
                        StandardCharsets.UTF_8));

        assertThatThrownBy(() -> client.upsertUseCase(15, "main", request))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("projectId=15")
                .hasMessageContaining("400")
                .hasMessageContaining("Поле name обязательно");
    }

    @Test
    @DisplayName("project недоступен — исключение с адресом")
    void reportsAnUnavailableProject() {
        when(restTemplate.exchange(anyString(), eq(HttpMethod.PUT), any(HttpEntity.class),
                eq(ProjectUseCaseUpsertResponse.class)))
                .thenThrow(new ResourceAccessException("Connection refused"));

        assertThatThrownBy(() -> client.upsertUseCase(15, "main", request))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("project-backend недоступен")
                .hasMessageContaining("http://project-backend/api/v1/project/15/use-case?branch=main");
    }
}
