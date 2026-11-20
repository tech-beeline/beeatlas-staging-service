package ru.beeline.staging.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.beeline.staging.domain.BeeAtlasPublicationLog;
import ru.beeline.staging.service.BeeAtlasMergeService;
import ru.beeline.staging.service.BeeAtlasPublicationLogService;

import java.time.LocalDateTime;
import java.util.List;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BeeAtlasPublicationsEndpointTest {

    private static final String URL = "/api/v1/beeatlas/publications";

    private BeeAtlasPublicationLogService publicationLogService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        publicationLogService = mock(BeeAtlasPublicationLogService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new BeeAtlasPublicationsController(publicationLogService, mock(BeeAtlasMergeService.class)))
                .build();
    }

    @Test
    @DisplayName("Две публикации MAPIC приходят в порядке publishedAt, затем id; у пайплайна sourceBranch=null")
    void returnsMapicHistoryInOrder() throws Exception {
        when(publicationLogService.findHistory("structurizr-architecture", "MAPIC"))
                .thenReturn(List.of(
                        entry(10L, 501L, "structurizr-architecture", "MAPIC", null, "develop", 17,
                                LocalDateTime.of(2026, 11, 3, 8, 15), 900L),
                        entry(11L, 501L, "structurizr-architecture", "MAPIC", "develop", "main", 24,
                                LocalDateTime.of(2026, 11, 3, 9, 0), 900L)));

        mockMvc.perform(get(URL)
                        .param("artifactType", "structurizr-architecture")
                        .param("artifactUid", "MAPIC"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(10))
                .andExpect(jsonPath("$[0].pipelineRunId").value(501))
                .andExpect(jsonPath("$[0].sourceBranch", nullValue()))
                .andExpect(jsonPath("$[0].targetBranch").value("develop"))
                .andExpect(jsonPath("$[0].createdByUserId").value(17))
                .andExpect(jsonPath("$[0].publishedAt").exists())
                .andExpect(jsonPath("$[0].rawDataRefId").value(900))
                .andExpect(jsonPath("$[1].id").value(11))
                .andExpect(jsonPath("$[1].sourceBranch").value("develop"))
                .andExpect(jsonPath("$[1].targetBranch").value("main"))
                .andExpect(jsonPath("$[1].pipelineRunId").value(501));

        verify(publicationLogService).findHistory("structurizr-architecture", "MAPIC");
    }

    @Test
    @DisplayName("Запрос PAY-UC не читает строки MAPIC — сервис вызывается только с переданным uid")
    void queriesExactArtifactUid() throws Exception {
        when(publicationLogService.findHistory("usecase", "PAY-UC")).thenReturn(List.of());

        mockMvc.perform(get(URL)
                        .param("artifactType", "usecase")
                        .param("artifactUid", "PAY-UC"))
                .andExpect(status().isOk())
                .andExpect(content().json("[]"));

        verify(publicationLogService).findHistory("usecase", "PAY-UC");
    }

    @Test
    @DisplayName("Артефакт без публикаций — 200 и пустой массив")
    void returnsEmptyArrayWhenNoRows() throws Exception {
        when(publicationLogService.findHistory("structurizr-architecture", "EMPTY"))
                .thenReturn(List.of());

        mockMvc.perform(get(URL)
                        .param("artifactType", "structurizr-architecture")
                        .param("artifactUid", "EMPTY"))
                .andExpect(status().isOk())
                .andExpect(content().json("[]"));
    }

    @Test
    @DisplayName("Пустой artifactType — 400, журнал не читается")
    void rejectsBlankArtifactType() throws Exception {
        mockMvc.perform(get(URL)
                        .param("artifactType", "  ")
                        .param("artifactUid", "MAPIC"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage")
                        .value("Тип артефакта не поддерживает историю публикаций"));

        verifyNoInteractions(publicationLogService);
    }

    @Test
    @DisplayName("Отсутствующий artifactType — 400")
    void rejectsMissingArtifactType() throws Exception {
        mockMvc.perform(get(URL).param("artifactUid", "MAPIC"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage")
                        .value("Тип артефакта не поддерживает историю публикаций"));

        verifyNoInteractions(publicationLogService);
    }

    @Test
    @DisplayName("Тип e2e-plantuml — 400, журнал не читается")
    void rejectsUnsupportedArtifactType() throws Exception {
        mockMvc.perform(get(URL)
                        .param("artifactType", "e2e-plantuml")
                        .param("artifactUid", "MAPIC"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage")
                        .value("Тип артефакта не поддерживает историю публикаций"));

        verify(publicationLogService, never()).findHistory(anyString(), anyString());
    }

    @Test
    @DisplayName("Пустой artifactUid — 400, журнал не читается")
    void rejectsBlankArtifactUid() throws Exception {
        mockMvc.perform(get(URL)
                        .param("artifactType", "structurizr-architecture")
                        .param("artifactUid", "  "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Не передан идентификатор артефакта"));

        verifyNoInteractions(publicationLogService);
    }

    @Test
    @DisplayName("Отсутствующий artifactUid — 400")
    void rejectsMissingArtifactUid() throws Exception {
        mockMvc.perform(get(URL).param("artifactType", "structurizr-architecture"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Не передан идентификатор артефакта"));

        verifyNoInteractions(publicationLogService);
    }

    @Test
    @DisplayName("Пустой sourceBranch в журнале отдаётся как null")
    void mapsBlankSourceBranchToNull() throws Exception {
        when(publicationLogService.findHistory("usecase", "UC-1"))
                .thenReturn(List.of(entry(1L, 10L, "usecase", "UC-1", "  ", "main", null,
                        LocalDateTime.of(2026, 11, 3, 8, 15), 5L)));

        mockMvc.perform(get(URL)
                        .param("artifactType", "usecase")
                        .param("artifactUid", "UC-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].sourceBranch", nullValue()))
                .andExpect(jsonPath("$[0].createdByUserId", nullValue()));
    }

    private static BeeAtlasPublicationLog entry(
            Long id,
            Long pipelineRunId,
            String artifactType,
            String artifactUid,
            String sourceBranch,
            String targetBranch,
            Integer createdByUserId,
            LocalDateTime publishedAt,
            Long rawDataRefId) {
        BeeAtlasPublicationLog entry = new BeeAtlasPublicationLog();
        entry.setId(id);
        entry.setPipelineRunId(pipelineRunId);
        entry.setArtifactType(artifactType);
        entry.setArtifactUid(artifactUid);
        entry.setSourceBranch(sourceBranch);
        entry.setTargetBranch(targetBranch);
        entry.setCreatedByUserId(createdByUserId);
        entry.setPublishedAt(publishedAt);
        entry.setRawDataRefId(rawDataRefId);
        return entry;
    }
}
