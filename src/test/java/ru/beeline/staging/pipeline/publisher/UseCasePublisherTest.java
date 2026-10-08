package ru.beeline.staging.pipeline.publisher;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.beeline.staging.client.ProjectClient;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertRequest;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertResponse;
import ru.beeline.staging.pipeline.manual.UseCaseReviewFixture;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.UseCaseCanonicalRepository;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static ru.beeline.staging.pipeline.manual.UseCaseReviewFixture.RAW_DATA_REF_ID;
import static ru.beeline.staging.pipeline.manual.UseCaseReviewFixture.RUN_ID;
import static ru.beeline.staging.pipeline.manual.UseCaseReviewFixture.USECASE_VERSION_ID;

class UseCasePublisherTest {

    private static final String ARTIFACT_UID = "15.UC-PAY";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private PipelineRunRepository pipelineRunRepository;
    private UseCaseCanonicalRepository canonicalRepository;
    private ProjectClient projectClient;
    private UseCasePublisher publisher;
    private PipelineRun run;

    @BeforeEach
    void setUp() throws Exception {
        pipelineRunRepository = mock(PipelineRunRepository.class);
        canonicalRepository = mock(UseCaseCanonicalRepository.class);
        projectClient = mock(ProjectClient.class);

        run = UseCaseReviewFixture.run(objectMapper);
        run.setArtifactUid(ARTIFACT_UID);
        when(pipelineRunRepository.findById(RUN_ID)).thenReturn(Optional.of(run));
        when(canonicalRepository.findVersionByRunId(RUN_ID)).thenReturn(Optional.of(UseCaseReviewFixture.version()));
        when(canonicalRepository.findSteps(USECASE_VERSION_ID)).thenReturn(UseCaseReviewFixture.steps());
        when(projectClient.upsertUseCase(anyInt(), anyString(), any()))
                .thenReturn(new ProjectUseCaseUpsertResponse(77, ARTIFACT_UID, 15, 5, "main"));

        publisher = new UseCasePublisher(pipelineRunRepository, canonicalRepository, projectClient,
                new UseCasePublishRequestMapper(objectMapper), objectMapper);
    }

    @Test
    @DisplayName("Публикация — PUT в project по id проекта из artifact_uid и ветке версии UseCase")
    void publishesTheUseCaseToProject() throws Exception {
        Map<String, Object> summary = publisher.publish(ARTIFACT_UID, "usecase", RAW_DATA_REF_ID, RUN_ID);

        ArgumentCaptor<ProjectUseCaseUpsertRequest> request = ArgumentCaptor.forClass(ProjectUseCaseUpsertRequest.class);
        verify(projectClient).upsertUseCase(eq(15), eq("main"), request.capture());
        assertThat(request.getValue().reqOperations()).hasSize(4);
        assertThat(request.getValue().useCaseCall()).hasSize(5);
        assertThat(summary).containsEntry("published", true)
                .containsEntry("projectId", 15)
                .containsEntry("useCaseId", 77)
                .containsEntry("operations", 4)
                .containsEntry("steps", 5);
    }

    @Test
    @DisplayName("Запуск без draft_json — публикация пропускается без ошибки")
    void skipsARunWithoutADraft() throws Exception {
        run.setDraftJson(null);

        Map<String, Object> summary = publisher.publish(ARTIFACT_UID, "usecase", RAW_DATA_REF_ID, RUN_ID);

        assertThat(summary).containsEntry("published", false).containsEntry("noDraftJson", true)
                .containsEntry("reason", "у запуска нет draft_json");
        verifyNoInteractions(projectClient);
    }

    @Test
    @DisplayName("Запуск без версии UseCase — публикация пропускается без ошибки")
    void skipsARunWithoutAUseCaseVersion() throws Exception {
        when(canonicalRepository.findVersionByRunId(RUN_ID)).thenReturn(Optional.empty());

        Map<String, Object> summary = publisher.publish(ARTIFACT_UID, "usecase", RAW_DATA_REF_ID, RUN_ID);

        assertThat(summary).containsEntry("published", false).containsEntry("noUseCaseVersion", true)
                .containsEntry("reason", "для запуска не записана версия UseCase");
        verifyNoInteractions(projectClient);
    }

    @Test
    @DisplayName("artifact_uid без id проекта — стадия падает, в project не ходим")
    void failsWithoutAProjectId() {
        assertThatThrownBy(() -> publisher.publish("UC-PAY", "usecase", RAW_DATA_REF_ID, RUN_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("не начинается с id проекта");
        verifyNoInteractions(projectClient);
    }
}
