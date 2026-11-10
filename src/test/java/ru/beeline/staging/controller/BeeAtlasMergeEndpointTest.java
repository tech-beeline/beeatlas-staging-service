package ru.beeline.staging.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.beeline.staging.domain.BeeAtlasPublicationLog;
import ru.beeline.staging.dto.beeatlas.BeeAtlasMergeRequest;
import ru.beeline.staging.pipeline.publisher.StructurizrArchitecturePublisher;
import ru.beeline.staging.pipeline.publisher.UseCasePublisher;
import ru.beeline.staging.service.BeeAtlasMergeService;
import ru.beeline.staging.service.BeeAtlasPublicationLogService;
import ru.beeline.staging.utils.Constant;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BeeAtlasMergeEndpointTest {

    private static final String URL = "/api/v1/beeatlas/merge";

    private final ObjectMapper objectMapper = new ObjectMapper();

    private BeeAtlasPublicationLogService publicationLogService;
    private StructurizrArchitecturePublisher architecturePublisher;
    private UseCasePublisher useCasePublisher;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        publicationLogService = mock(BeeAtlasPublicationLogService.class);
        architecturePublisher = mock(StructurizrArchitecturePublisher.class);
        useCasePublisher = mock(UseCasePublisher.class);
        BeeAtlasMergeService mergeService = new BeeAtlasMergeService(
                publicationLogService, architecturePublisher, useCasePublisher);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new BeeAtlasPublicationsController(mock(BeeAtlasPublicationLogService.class), mergeService))
                .build();
    }

    @Test
    @DisplayName("Мердж MAPIC develop→main публикует канон найденной строки и возвращает новую строку журнала")
    void mergesArchitectureFromSourceBranch() throws Exception {
        BeeAtlasPublicationLog source = journal(10L, 501L, "structurizr-architecture", "MAPIC",
                null, "develop", 17, 900L);
        BeeAtlasPublicationLog written = journal(11L, 501L, "structurizr-architecture", "MAPIC",
                "develop", "main", 24, 900L);
        when(publicationLogService.findLatestInBranch("structurizr-architecture", "MAPIC", "develop"))
                .thenReturn(Optional.of(source));
        when(architecturePublisher.publishToBranch(eq(900L), eq(501L), eq("main"), eq("develop"), eq(24)))
                .thenReturn(new StructurizrArchitecturePublisher.ArchitecturePublishResult(
                        java.util.Map.of("published", true), written));

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(Constant.USER_ID_HEADER, "24")
                        .content(objectMapper.writeValueAsString(
                                new BeeAtlasMergeRequest("structurizr-architecture", "MAPIC", "develop", "main"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(11))
                .andExpect(jsonPath("$.pipelineRunId").value(501))
                .andExpect(jsonPath("$.sourceBranch").value("develop"))
                .andExpect(jsonPath("$.targetBranch").value("main"))
                .andExpect(jsonPath("$.rawDataRefId").value(900))
                .andExpect(jsonPath("$.createdByUserId").value(24));

        verifyNoInteractions(useCasePublisher);
    }

    @Test
    @DisplayName("usecase PAY-UC мерджится через use-case publisher")
    void mergesUseCase() throws Exception {
        BeeAtlasPublicationLog source = journal(5L, 42L, "usecase", "PAY-UC", null, "develop", 17, 420L);
        BeeAtlasPublicationLog written = journal(6L, 42L, "usecase", "PAY-UC", "develop", "main", null, 420L);
        when(publicationLogService.findLatestInBranch("usecase", "PAY-UC", "develop"))
                .thenReturn(Optional.of(source));
        when(useCasePublisher.publishToBranch(eq(42L), eq("main"), eq("develop"), isNull()))
                .thenReturn(new UseCasePublisher.UseCasePublishResult(
                        java.util.Map.of("published", true), written));

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new BeeAtlasMergeRequest("usecase", "PAY-UC", "develop", "main"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.artifactUid").value("PAY-UC"))
                .andExpect(jsonPath("$.sourceBranch").value("develop"))
                .andExpect(jsonPath("$.targetBranch").value("main"));

        verifyNoInteractions(architecturePublisher);
    }

    @Test
    @DisplayName("Нет публикации в ветку-источник — 404, publisher не вызывается")
    void returns404WhenSourceMissing() throws Exception {
        when(publicationLogService.findLatestInBranch(any(), any(), any())).thenReturn(Optional.empty());

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new BeeAtlasMergeRequest("structurizr-architecture", "MAPIC", "develop", "main"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorMessage")
                        .value("Нет успешной публикации артефакта в ветку-источник"));

        verify(architecturePublisher, never()).publishToBranch(anyLong(), any(), any(), any(), any());
        verifyNoInteractions(useCasePublisher);
    }

    @Test
    @DisplayName("Develop и develop — 400, publisher не вызывается")
    void rejectsSameBranchesIgnoringCase() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new BeeAtlasMergeRequest("structurizr-architecture", "MAPIC", "Develop", "develop"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage")
                        .value("Ветка-источник и ветка назначения совпадают"));

        verifyNoInteractions(publicationLogService);
        verifyNoInteractions(architecturePublisher);
    }

    @Test
    @DisplayName("Неподдерживаемый тип — 400")
    void rejectsUnsupportedType() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new BeeAtlasMergeRequest("e2e-plantuml", "X", "develop", "main"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Тип артефакта не поддерживает мердж"));

        verifyNoInteractions(publicationLogService);
    }

    @Test
    @DisplayName("Пустой artifactUid — 400")
    void rejectsBlankUid() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new BeeAtlasMergeRequest("usecase", "  ", "develop", "main"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Не передан идентификатор артефакта"));
    }

    @Test
    @DisplayName("Пустые ветки — 400")
    void rejectsBlankBranches() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new BeeAtlasMergeRequest("usecase", "PAY-UC", "", "main"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage")
                        .value("Ветка-источник и ветка назначения обязательны"));
    }

    @Test
    @DisplayName("Ветка длиннее 64 — 400")
    void rejectsTooLongBranch() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new BeeAtlasMergeRequest("usecase", "PAY-UC", "a".repeat(65), "main"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Поле branch длиннее 64 символов"));
    }

    private static BeeAtlasPublicationLog journal(
            Long id, Long runId, String type, String uid, String source, String target,
            Integer author, Long rawDataRefId) {
        BeeAtlasPublicationLog entry = new BeeAtlasPublicationLog();
        entry.setId(id);
        entry.setPipelineRunId(runId);
        entry.setArtifactType(type);
        entry.setArtifactUid(uid);
        entry.setSourceBranch(source);
        entry.setTargetBranch(target);
        entry.setCreatedByUserId(author);
        entry.setPublishedAt(LocalDateTime.of(2026, 11, 3, 8, 15));
        entry.setRawDataRefId(rawDataRefId);
        return entry;
    }
}
