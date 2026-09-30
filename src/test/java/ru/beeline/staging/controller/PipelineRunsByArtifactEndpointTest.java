package ru.beeline.staging.controller;

import io.swagger.v3.oas.annotations.Operation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import ru.beeline.staging.dto.rundetails.PipelineRunDetails;
import ru.beeline.staging.dto.rundetails.PipelineStageLogDto;
import ru.beeline.staging.repository.ChildPipelineRunRepository;
import ru.beeline.staging.repository.PipelineRunDetailsRepository;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.ScanRunRepository;
import ru.beeline.staging.service.PipelineRunStatusService;
import ru.beeline.staging.service.PipelineRunTextSearchService;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PipelineRunsByArtifactEndpointTest {

    private static final String URL = "/api/v1/pipeline-runs/by-artifact";
    private static final String UID = "{8F2A61C4-0B7E-4d1a-9C3E-5A7B2E9D1F00}/РБС v2";

    private PipelineRunDetailsRepository detailsRepository;
    private PipelineRunTextSearchService textSearchService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        detailsRepository = mock(PipelineRunDetailsRepository.class);
        textSearchService = mock(PipelineRunTextSearchService.class);
        PipelineRunsController controller = new PipelineRunsController(
                mock(ScanRunRepository.class),
                detailsRepository,
                mock(PipelineRunRepository.class),
                mock(ChildPipelineRunRepository.class),
                textSearchService,
                mock(PipelineRunStatusService.class));
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    @DisplayName("Без artifact-uid запрос отклоняется")
    void rejectsARequestWithoutTheUid() throws Exception {
        mockMvc.perform(get(URL))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Не передан обязательный параметр artifact-uid"));

        verifyNoInteractions(detailsRepository);
    }

    @Test
    @DisplayName("Пустой artifact-uid равнозначен отсутствию")
    void rejectsABlankUid() throws Exception {
        mockMvc.perform(get(URL).param("artifact-uid", "   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Не передан обязательный параметр artifact-uid"));

        verifyNoInteractions(detailsRepository);
    }

    @Test
    @DisplayName("artifact-uid длиннее 255 символов отклоняется")
    void rejectsAnUidLongerThanTheLimit() throws Exception {
        mockMvc.perform(get(URL).param("artifact-uid", "a".repeat(256)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Длина artifact-uid превышает 255 символов"));

        verifyNoInteractions(detailsRepository);
    }

    @Test
    @DisplayName("artifact-uid ровно в 255 символов принимается")
    void acceptsAnUidOfExactlyTheLimit() throws Exception {
        when(detailsRepository.findByArtifactUid(any(), any(), anyInt(), anyInt())).thenReturn(List.of());

        mockMvc.perform(get(URL).param("artifact-uid", "a".repeat(255)))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Пустое значение artifact-type отклоняется")
    void rejectsABlankArtifactType() throws Exception {
        mockMvc.perform(get(URL).param("artifact-uid", UID).param("artifact-type", "  "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Пустое значение параметра artifact-type"));

        verifyNoInteractions(detailsRepository);
    }

    @Test
    @DisplayName("Отрицательные limit и offset отклоняются")
    void rejectsNegativePagingParameters() throws Exception {
        mockMvc.perform(get(URL).param("artifact-uid", UID).param("limit", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Параметры limit и offset не могут быть отрицательными"));

        mockMvc.perform(get(URL).param("artifact-uid", UID).param("offset", "-5"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Параметры limit и offset не могут быть отрицательными"));

        verify(detailsRepository, never()).findByArtifactUid(any(), any(), anyInt(), anyInt());
    }

    @Test
    @DisplayName("uid с кириллицей, пробелами, скобками и слэшем доходит до запроса без изменений")
    void passesTheUidDownUntouched() throws Exception {
        when(detailsRepository.findByArtifactUid(any(), any(), anyInt(), anyInt())).thenReturn(List.of());

        mockMvc.perform(get(URL).param("artifact-uid", UID))
                .andExpect(status().isOk());

        verify(detailsRepository).findByArtifactUid(UID, null, 50, 0);
    }

    @Test
    @DisplayName("Без artifact-type отдаются запуски всех типов в формате /details вместе со стадиями")
    void returnsRunsOfEveryTypeInTheDetailsFormat() throws Exception {
        when(detailsRepository.findByArtifactUid(any(), any(), anyInt(), anyInt())).thenReturn(List.of(
                details(2656400L, 2656400L, "e2e-plantuml", "failed"),
                details(2656311L, 2656224L, "metric-queries", "completed")));

        mockMvc.perform(get(URL).param("artifact-uid", UID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].runId").value(2656400))
                .andExpect(jsonPath("$[0].artifactType").value("e2e-plantuml"))
                .andExpect(jsonPath("$[0].status").value("failed"))
                .andExpect(jsonPath("$[1].runId").value(2656311))
                .andExpect(jsonPath("$[1].scanRunId").value(2656224))
                .andExpect(jsonPath("$[1].artifactUid").value(UID))
                .andExpect(jsonPath("$[1].artifactName").value("РБС"))
                .andExpect(jsonPath("$[1].artifactType").value("metric-queries"))
                .andExpect(jsonPath("$[1].sourceName").value("Sparx EA"))
                .andExpect(jsonPath("$[1].rawDataRefId").value(326259))
                .andExpect(jsonPath("$[1].batch").value(3036))
                .andExpect(jsonPath("$[1].stages[0].stageName").value("adapter"))
                .andExpect(jsonPath("$[1].stages[0].status").value("completed"));
    }

    @Test
    @DisplayName("artifact-type передаётся в запрос обрезанным, регистр не меняется — сравнение без учёта регистра делает запрос")
    void passesTheArtifactTypeFilterDownTrimmed() throws Exception {
        when(detailsRepository.findByArtifactUid(any(), any(), anyInt(), anyInt())).thenReturn(List.of());

        mockMvc.perform(get(URL).param("artifact-uid", UID).param("artifact-type", " E2E-PlantUML "))
                .andExpect(status().isOk());

        verify(detailsRepository).findByArtifactUid(UID, "E2E-PlantUML", 50, 0);
    }

    @Test
    @DisplayName("Свои limit и offset доходят до запроса")
    void passesPagingParametersDown() throws Exception {
        when(detailsRepository.findByArtifactUid(any(), any(), anyInt(), anyInt())).thenReturn(List.of());

        mockMvc.perform(get(URL).param("artifact-uid", UID).param("limit", "10").param("offset", "20"))
                .andExpect(status().isOk());

        verify(detailsRepository).findByArtifactUid(UID, null, 10, 20);
    }

    @Test
    @DisplayName("Неизвестный uid — 200 и пустой массив, а не 404")
    void returnsAnEmptyArrayForAnUnknownUid() throws Exception {
        when(detailsRepository.findByArtifactUid(any(), any(), anyInt(), anyInt())).thenReturn(List.of());

        mockMvc.perform(get(URL).param("artifact-uid", "нет-такого"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    @DisplayName("Сырой контент не читается: текстовый поиск не участвует")
    void doesNotTouchTheRawContentSearch() throws Exception {
        when(detailsRepository.findByArtifactUid(any(), any(), anyInt(), anyInt()))
                .thenReturn(List.of(details(2656311L, 2656224L, "metric-queries", "completed")));

        mockMvc.perform(get(URL).param("artifact-uid", UID))
                .andExpect(status().isOk());

        verifyNoInteractions(textSearchService);
    }

    @Test
    @DisplayName("Метод описан в Swagger")
    void isDescribedInSwagger() {
        Method method = Arrays.stream(PipelineRunsController.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(GetMapping.class))
                .filter(m -> Arrays.asList(m.getAnnotation(GetMapping.class).value()).contains("/by-artifact")
                        || Arrays.asList(m.getAnnotation(GetMapping.class).path()).contains("/by-artifact"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Нет GET-метода /by-artifact"));

        Operation operation = method.getAnnotation(Operation.class);
        assertThat(operation).as("@Operation на методе /by-artifact").isNotNull();
        assertThat(operation.summary()).isNotBlank();
    }

    private static PipelineRunDetails details(Long runId, Long scanRunId, String artifactType, String status) {
        PipelineStageLogDto adapter = new PipelineStageLogDto(4167639L, "adapter", "completed", "РБС",
                "rawDataRefId=326259", null,
                LocalDateTime.of(2026, 9, 22, 9, 39, 8), LocalDateTime.of(2026, 9, 22, 9, 39, 8), null);
        return new PipelineRunDetails(runId, scanRunId, UID, "РБС", artifactType, status, "Sparx EA",
                LocalDateTime.of(2026, 9, 22, 9, 36, 33), LocalDateTime.of(2026, 9, 22, 9, 39, 8),
                LocalDateTime.of(2026, 9, 22, 9, 39, 8), 1664L, 326259L, 3036L, List.of(adapter));
    }
}
