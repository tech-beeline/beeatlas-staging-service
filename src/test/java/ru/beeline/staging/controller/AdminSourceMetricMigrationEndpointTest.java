/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.beeline.staging.migration.SourceMetricMigrationReport;
import ru.beeline.staging.migration.SourceMetricMigrationService;
import ru.beeline.staging.repository.ConfigurationRepository;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.service.ArtifactNoticeService;
import ru.beeline.staging.service.PipelineExecutionService;
import ru.beeline.staging.service.PipelineRunService;
import ru.beeline.staging.worker.PipelineTickScheduler;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminSourceMetricMigrationEndpointTest {

    private SourceMetricMigrationService migrationService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        migrationService = mock(SourceMetricMigrationService.class);
        AdminController controller = new AdminController(
                mock(ConfigurationRepository.class),
                mock(PipelineTickScheduler.class),
                mock(PipelineExecutionService.class),
                mock(PipelineRunService.class),
                mock(PipelineRunRepository.class),
                mock(ArtifactNoticeService.class),
                migrationService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    @DisplayName("POST /admin/migrate/source-metric по умолчанию выполняет dry-run")
    void runsDryRunByDefault() throws Exception {
        when(migrationService.migrate(true)).thenReturn(SourceMetricMigrationReport.builder()
                .dryRun(true)
                .summary(Map.of("totalEaObjects", 1))
                .items(List.of())
                .build());

        mockMvc.perform(post("/admin/migrate/source-metric").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dryRun").value(true))
                .andExpect(jsonPath("$.summary.totalEaObjects").value(1));

        verify(migrationService).migrate(true);
    }

    @Test
    @DisplayName("POST /admin/migrate/source-metric возвращает 500 при непредвиденной ошибке")
    void returnsInternalServerErrorOnUnexpectedFailure() throws Exception {
        when(migrationService.migrate(false)).thenThrow(new IllegalStateException("unexpected"));

        mockMvc.perform(post("/admin/migrate/source-metric")
                        .param("dryRun", "false")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.errorMessage").value("unexpected"));
    }
}
