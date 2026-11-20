package ru.beeline.staging.pipeline.manual;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.dto.pipelinerun.PipelineRunDecisionsRequest;
import ru.beeline.staging.dto.pipelinerun.UseCaseMappingRequest;
import ru.beeline.staging.exception.PipelineRunBadRequestException;
import ru.beeline.staging.repository.ImportDecisionRepository;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.service.PipelineExecutionService;
import ru.beeline.staging.service.PipelineHitlService;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StructurizrSequenceManualOperationsTest {

    private static final long RUN_ID = 501L;
    private static final String TYPE = "structurizr-sequence";
    private static final String DRAFT = "{\"alias\":\"CHECKOUT\",\"branch\":\"design\",\"docId\":42,"
            + "\"sequences\":[{\"uid\":\"checkout\",\"name\":\"checkout\",\"description\":null,\"calls\":["
            + "{\"order\":0,\"type\":\"POST\",\"name\":\"/orders\",\"productAlias\":\"CHECKOUT\","
            + "\"match\":{\"status\":\"matched\",\"connectionOperationId\":20},\"calls\":[]}]}]}";

    private PipelineRunRepository pipelineRunRepository;
    private PipelineExecutionService pipelineExecutionService;
    private ImportDecisionRepository importDecisionRepository;
    private StructurizrSequenceManualOperations handler;
    private ManualOperations manualOperations;
    private PipelineHitlService hitlService;
    private UseCaseMappingService useCaseMappingService;
    private PipelineRun run;

    @BeforeEach
    void setUp() {
        pipelineRunRepository = mock(PipelineRunRepository.class);
        pipelineExecutionService = mock(PipelineExecutionService.class);
        importDecisionRepository = mock(ImportDecisionRepository.class);
        handler = new StructurizrSequenceManualOperations(pipelineRunRepository, new ObjectMapper());
        manualOperations = new ManualOperations(List.of(handler,
                new E2ePlantUmlManualOperations(pipelineRunRepository, new ObjectMapper())));
        manualOperations.init();
        useCaseMappingService = mock(UseCaseMappingService.class);
        hitlService = new PipelineHitlService(pipelineRunRepository, importDecisionRepository, pipelineExecutionService,
                new SimpleMeterRegistry(), manualOperations, useCaseMappingService);

        run = new PipelineRun();
        run.setId(RUN_ID);
        run.setArtifactType(TYPE);
        run.setStatus("awaiting_review");
        run.setDraftJson(DRAFT);
        when(pipelineRunRepository.findById(RUN_ID)).thenReturn(Optional.of(run));
    }

    @Test
    @DisplayName("После saver при наличии sequences прогон встаёт на паузу, контекст — JSON прогона")
    void pausesWithRunDraftAsContextWhenSequencesExist() {
        assertThat(manualOperations.reviewable(TYPE, RUN_ID)).isTrue();
        assertThat(manualOperations.pauseContext(TYPE, RUN_ID).path("alias").asText()).isEqualTo("CHECKOUT");
        assertThat(manualOperations.pauseContext(TYPE, RUN_ID).path("docId").asLong()).isEqualTo(42L);
        assertThat(manualOperations.pauseContext(TYPE, RUN_ID).path("sequences").get(0).path("calls").get(0)
                .path("match").path("connectionOperationId").asInt()).isEqualTo(20);
        assertThat(manualOperations.unmappedParts(TYPE, RUN_ID)).isEmpty();
    }

    @Test
    @DisplayName("POST .../decisions для structurizr-sequence — 400: доступны только apply и decline")
    void rejectsDecisions() {
        PipelineRunDecisionsRequest request = new PipelineRunDecisionsRequest();
        request.setDecisions(List.of(new PipelineRunDecisionsRequest.Decision()));

        assertThatThrownBy(() -> hitlService.decide(RUN_ID, request))
                .isInstanceOf(PipelineRunBadRequestException.class)
                .hasMessage("Для типа structurizr-sequence решения не принимаются: доступны только apply и decline");
        verifyNoInteractions(importDecisionRepository);
        verify(pipelineRunRepository, never()).markReviewing(anyLong());
        assertThat(run.getDraftJson()).isEqualTo(DRAFT);
    }

    @Test
    @DisplayName("SFDM-4268: POST .../usecase-mappings — 400 для любого типа, connectionOperationId не меняется")
    void rejectsUseCaseMappings() {
        for (String type : List.of("map_existing", "planned", "product", "exists_unspecified", "develop",
                "not_a_call")) {
            UseCaseMappingRequest request = new UseCaseMappingRequest();
            request.setType(type);
            request.setOperationId("op-1");
            assertThatThrownBy(() -> hitlService.mapUseCase(RUN_ID, request))
                    .isInstanceOf(PipelineRunBadRequestException.class)
                    .hasMessage("Сопоставления поддерживаются только для usecase: artifactType=structurizr-sequence");
        }
        verifyNoInteractions(useCaseMappingService);
        verify(pipelineRunRepository, never()).markReviewing(anyLong());
        verify(pipelineRunRepository, never()).saveDraftJson(anyLong(), anyString());
        assertThat(run.getDraftJson()).isEqualTo(DRAFT);
    }

    @Test
    @DisplayName("Пустой или битый draft_json — result = null, пауза не нужна")
    void emptyOrBrokenDraftGivesNull() {
        run.setDraftJson("  ");
        assertThat(manualOperations.pauseContext(TYPE, RUN_ID)).isNull();
        assertThat(manualOperations.reviewable(TYPE, RUN_ID)).isFalse();

        run.setDraftJson("{not json");
        assertThat(manualOperations.pauseContext(TYPE, RUN_ID)).isNull();
        assertThat(manualOperations.reviewable(TYPE, RUN_ID)).isFalse();
    }

    @Test
    @DisplayName("Нет sequences в draft — пауза не нужна, прогон завершится без публикации")
    void emptySequencesDoNotRequirePause() {
        run.setDraftJson("{\"alias\":\"CHECKOUT\",\"branch\":\"main\",\"docId\":42,\"sequences\":[]}");

        assertThat(manualOperations.pauseContext(TYPE, RUN_ID).path("sequences")).isEmpty();
        assertThat(manualOperations.reviewable(TYPE, RUN_ID)).isFalse();
    }

    @Test
    @DisplayName("decline завершает прогон без публикации: цепочка до publisher не продолжается")
    void declineDoesNotPublish() {
        when(pipelineRunRepository.markDeclined(RUN_ID)).thenReturn(1);

        assertThat(hitlService.decline(RUN_ID).status()).isEqualTo("completed_without_publish");
        verify(pipelineExecutionService, never()).submitArtifactChain(anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("apply продолжает цепочку к publisher без решений по частям")
    void applyContinuesToPublisher() {
        when(pipelineRunRepository.markApplying(RUN_ID)).thenReturn(1);

        assertThat(hitlService.apply(RUN_ID, null).status()).isEqualTo("applying");
        verify(pipelineExecutionService).submitArtifactChain(RUN_ID, TYPE, TYPE);
    }
}
