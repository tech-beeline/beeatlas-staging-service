package ru.beeline.staging.pipeline.saver;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.beeline.staging.pipeline.transformer.E2ESequenceSnapshot;
import ru.beeline.staging.pipeline.transformer.StructurizrE2eSnapshot;
import ru.beeline.staging.service.PipelineRunService;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class E2ECanonicalSaverTest {

    private static final long REF_ID = 900L;
    private static final long RUN_ID = 901L;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private E2eCanonicalSnapshotSaver snapshotSaver;
    private E2ECanonicalSaver saver;

    @BeforeEach
    void setUp() {
        snapshotSaver = mock(E2eCanonicalSnapshotSaver.class);
        PipelineRunService pipelineRunService = mock(PipelineRunService.class);
        when(pipelineRunService.findExistingBatchForRef(anyString(), anyString(), any())).thenReturn(Optional.empty());
        E2eCanonicalSnapshotSaver.SaveStats stats = new E2eCanonicalSnapshotSaver.SaveStats();
        stats.setBatchId(55L);
        when(snapshotSaver.saveSnapshots(any(), anyLong(), any(), anyString(), anyString())).thenReturn(stats);
        when(snapshotSaver.saveSnapshot(any(), anyLong(), any(), anyString(), anyString())).thenReturn(stats);
        saver = new E2ECanonicalSaver(snapshotSaver, pipelineRunService, objectMapper);
    }

    @Test
    @DisplayName("structurizr-sequence: каждый снимок диаграммы сохраняется тем же E2eCanonicalSnapshotSaver")
    void savesEveryStructurizrScenario() throws Exception {
        StructurizrE2eSnapshot snapshot = new StructurizrE2eSnapshot();
        snapshot.getScenarios().add(scenario("checkout"));
        snapshot.getScenarios().add(scenario("pay-only"));

        saver.save("CHECKOUT", "structurizr-sequence", REF_ID, RUN_ID, objectMapper.writeValueAsString(snapshot));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<E2ESequenceSnapshot>> captor = ArgumentCaptor.forClass(List.class);
        verify(snapshotSaver).saveSnapshots(captor.capture(), eq(REF_ID), eq(RUN_ID), eq("CHECKOUT"),
                eq("structurizr-sequence"));
        assertThat(captor.getValue()).extracting(s -> s.getE2eScenario().getUid())
                .containsExactly("checkout", "pay-only");
    }

    @Test
    @DisplayName("Пустой список сценариев до E2eCanonicalSnapshotSaver не доходит")
    void neverSavesEmptyScenarioList() throws Exception {
        String empty = objectMapper.writeValueAsString(new StructurizrE2eSnapshot());

        assertThatThrownBy(() -> saver.save("CHECKOUT", "structurizr-sequence", REF_ID, RUN_ID, empty))
                .isInstanceOf(IllegalStateException.class);
        verify(snapshotSaver, never()).saveSnapshots(any(), anyLong(), any(), anyString(), anyString());
    }

    @Test
    @DisplayName("e2e-plantuml по-прежнему сохраняет один снимок")
    void plantUmlStillSavesSingleSnapshot() throws Exception {
        saver.save("E2E-1", "e2e-plantuml", REF_ID, RUN_ID, objectMapper.writeValueAsString(scenario("E2E-1")));

        verify(snapshotSaver).saveSnapshot(any(E2ESequenceSnapshot.class), eq(REF_ID), eq(RUN_ID), eq("E2E-1"),
                eq("e2e-plantuml"));
    }

    private static E2ESequenceSnapshot scenario(String uid) {
        E2ESequenceSnapshot snapshot = new E2ESequenceSnapshot();
        E2ESequenceSnapshot.E2eScenarioDraft draft = new E2ESequenceSnapshot.E2eScenarioDraft();
        draft.setUid(uid);
        draft.setExtUid(uid);
        snapshot.setE2eScenario(draft);
        return snapshot;
    }
}
