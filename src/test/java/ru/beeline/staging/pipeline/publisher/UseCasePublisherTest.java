package ru.beeline.staging.pipeline.publisher;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.beeline.staging.client.ProjectClient;
import ru.beeline.staging.domain.BeeAtlasPublicationLog;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertRequest;
import ru.beeline.staging.dto.project.ProjectUseCaseUpsertResponse;
import ru.beeline.staging.pipeline.manual.UseCaseReviewFixture;
import ru.beeline.staging.repository.PipelineRunRepository;
import ru.beeline.staging.repository.UseCaseCanonicalRepository;
import ru.beeline.staging.service.BeeAtlasPublicationLogService;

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

    private static final String ARTIFACT_UID = "12.PAY-UC";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private PipelineRunRepository pipelineRunRepository;
    private UseCaseCanonicalRepository canonicalRepository;
    private ProjectClient projectClient;
    private BeeAtlasPublicationLogService publicationLogService;
    private UseCasePublisher publisher;
    private PipelineRun run;

    @BeforeEach
    void setUp() throws Exception {
        pipelineRunRepository = mock(PipelineRunRepository.class);
        canonicalRepository = mock(UseCaseCanonicalRepository.class);
        projectClient = mock(ProjectClient.class);
        publicationLogService = mock(BeeAtlasPublicationLogService.class);

        run = UseCaseReviewFixture.run(objectMapper);
        run.setArtifactUid(ARTIFACT_UID);
        run.setCreatedByUserId(17);
        when(pipelineRunRepository.findById(RUN_ID)).thenReturn(Optional.of(run));
        when(canonicalRepository.findVersionByRunId(RUN_ID)).thenReturn(Optional.of(
                new UseCaseCanonicalRepository.UseCaseVersionRow(
                        USECASE_VERSION_ID, 1L, "PAY-UC", "Оплата заказа", "PRJ-1", "develop",
                        "{\"bi_step_code\":\"BI-12\"}")));
        when(canonicalRepository.findSteps(USECASE_VERSION_ID)).thenReturn(UseCaseReviewFixture.steps());
        when(projectClient.upsertUseCase(anyInt(), anyString(), any()))
                .thenReturn(new ProjectUseCaseUpsertResponse(77, ARTIFACT_UID, 12, 5, "develop"));
        when(publicationLogService.insert(any())).thenAnswer(invocation -> {
            BeeAtlasPublicationLog entry = invocation.getArgument(0);
            entry.setId(11L);
            return entry;
        });

        publisher = new UseCasePublisher(pipelineRunRepository, canonicalRepository, projectClient,
                new UseCasePublishRequestMapper(objectMapper), publicationLogService, objectMapper);
    }

    @Test
    @DisplayName("Публикация — PUT в project по id проекта из artifact_uid и ветке версии UseCase")
    void publishesTheUseCaseToProject() throws Exception {
        Map<String, Object> summary = publisher.publish(ARTIFACT_UID, "usecase", RAW_DATA_REF_ID, RUN_ID);

        ArgumentCaptor<ProjectUseCaseUpsertRequest> request = ArgumentCaptor.forClass(ProjectUseCaseUpsertRequest.class);
        verify(projectClient).upsertUseCase(eq(12), eq("develop"), request.capture());
        assertThat(request.getValue().reqOperations()).hasSize(4);
        assertThat(request.getValue().useCaseCall()).hasSize(5);
        assertThat(summary).containsEntry("published", true)
                .containsEntry("projectId", 12)
                .containsEntry("useCaseId", 77)
                .containsEntry("operations", 4)
                .containsEntry("steps", 5);
    }

    @Test
    @DisplayName("Успешный пайплайн пишет журнал: PAY-UC, пустой sourceBranch, ветка версии, автор прогона")
    void pipelineSuccessWritesJournalRow() throws Exception {
        publisher.publish(ARTIFACT_UID, "usecase", RAW_DATA_REF_ID, RUN_ID);

        ArgumentCaptor<BeeAtlasPublicationLog> entry = ArgumentCaptor.forClass(BeeAtlasPublicationLog.class);
        verify(publicationLogService).insert(entry.capture());
        assertThat(entry.getValue().getPipelineRunId()).isEqualTo(RUN_ID);
        assertThat(entry.getValue().getArtifactType()).isEqualTo("usecase");
        assertThat(entry.getValue().getArtifactUid()).isEqualTo("PAY-UC");
        assertThat(entry.getValue().getSourceBranch()).isNull();
        assertThat(entry.getValue().getTargetBranch()).isEqualTo("develop");
        assertThat(entry.getValue().getCreatedByUserId()).isEqualTo(17);
        assertThat(entry.getValue().getRawDataRefId()).isEqualTo(RAW_DATA_REF_ID);
        assertThat(entry.getValue().getPublishedAt()).isNotNull();
    }

    @Test
    @DisplayName("Общая публикация мерджа шлёт PUT с targetBranch и пишет строку с ветками")
    void commonPublishUsesTargetBranchAndWritesJournal() throws Exception {
        UseCasePublisher.UseCasePublishResult result =
                publisher.publishToBranch(RUN_ID, "main", "develop", 24);

        verify(projectClient).upsertUseCase(eq(12), eq("main"), any());
        ArgumentCaptor<BeeAtlasPublicationLog> entry = ArgumentCaptor.forClass(BeeAtlasPublicationLog.class);
        verify(publicationLogService).insert(entry.capture());
        assertThat(entry.getValue().getArtifactUid()).isEqualTo("PAY-UC");
        assertThat(entry.getValue().getSourceBranch()).isEqualTo("develop");
        assertThat(entry.getValue().getTargetBranch()).isEqualTo("main");
        assertThat(entry.getValue().getCreatedByUserId()).isEqualTo(24);
        assertThat(entry.getValue().getPipelineRunId()).isEqualTo(RUN_ID);
        assertThat(result.journalEntry().getId()).isEqualTo(11L);
    }

    @Test
    @DisplayName("Запуск без draft_json — публикация пропускается без ошибки и без журнала")
    void skipsARunWithoutADraft() throws Exception {
        run.setDraftJson(null);

        Map<String, Object> summary = publisher.publish(ARTIFACT_UID, "usecase", RAW_DATA_REF_ID, RUN_ID);

        assertThat(summary).containsEntry("published", false).containsEntry("noDraftJson", true)
                .containsEntry("reason", "у запуска нет draft_json");
        verifyNoInteractions(projectClient);
        verifyNoInteractions(publicationLogService);
    }

    @Test
    @DisplayName("Запуск без версии UseCase — публикация пропускается без ошибки и без журнала")
    void skipsARunWithoutAUseCaseVersion() throws Exception {
        when(canonicalRepository.findVersionByRunId(RUN_ID)).thenReturn(Optional.empty());

        Map<String, Object> summary = publisher.publish(ARTIFACT_UID, "usecase", RAW_DATA_REF_ID, RUN_ID);

        assertThat(summary).containsEntry("published", false).containsEntry("noUseCaseVersion", true)
                .containsEntry("reason", "для запуска не записана версия UseCase");
        verifyNoInteractions(projectClient);
        verifyNoInteractions(publicationLogService);
    }

    @Test
    @DisplayName("Ошибка project-backend не пишет журнал")
    void projectBackendErrorDoesNotWriteJournal() {
        when(projectClient.upsertUseCase(anyInt(), anyString(), any()))
                .thenThrow(new RuntimeException("project down"));

        assertThatThrownBy(() -> publisher.publish(ARTIFACT_UID, "usecase", RAW_DATA_REF_ID, RUN_ID))
                .hasMessageContaining("project down");
        verifyNoInteractions(publicationLogService);
    }

    @Test
    @DisplayName("artifact_uid без id проекта — стадия падает, в project не ходим")
    void failsWithoutAProjectId() {
        assertThatThrownBy(() -> publisher.publish("UC-PAY", "usecase", RAW_DATA_REF_ID, RUN_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("не начинается с id проекта");
        verifyNoInteractions(projectClient);
        verifyNoInteractions(publicationLogService);
    }

    @Test
    @DisplayName("journalArtifactUid: хвост после точки для projectId.uid, иначе весь uid")
    void journalArtifactUidExtractsCode() {
        assertThat(UseCasePublisher.journalArtifactUid("12.PAY-UC")).isEqualTo("PAY-UC");
        assertThat(UseCasePublisher.journalArtifactUid("PAY-UC")).isEqualTo("PAY-UC");
    }
}
