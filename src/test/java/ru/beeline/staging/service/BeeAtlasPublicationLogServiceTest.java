package ru.beeline.staging.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import ru.beeline.staging.domain.BeeAtlasPublicationLog;
import ru.beeline.staging.repository.BeeAtlasPublicationLogRepository;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BeeAtlasPublicationLogServiceTest {

    @Mock
    private BeeAtlasPublicationLogRepository repository;

    @InjectMocks
    private BeeAtlasPublicationLogService service;

    @Test
    @DisplayName("insert сохраняет строку журнала через repository.save")
    void insertPersistsEntry() {
        BeeAtlasPublicationLog entry = new BeeAtlasPublicationLog();
        entry.setPipelineRunId(501L);
        entry.setArtifactType("structurizr-architecture");
        entry.setArtifactUid("MAPIC");
        entry.setTargetBranch("develop");
        entry.setPublishedAt(LocalDateTime.of(2026, 11, 3, 8, 15));
        entry.setRawDataRefId(900L);

        BeeAtlasPublicationLog saved = new BeeAtlasPublicationLog();
        saved.setId(10L);
        when(repository.save(entry)).thenReturn(saved);

        assertThat(service.insert(entry).getId()).isEqualTo(10L);
        verify(repository).save(entry);
    }

    @Test
    @DisplayName("findHistory делегирует в repository с сортировкой publishedAt, id")
    void findHistoryDelegatesToRepository() {
        List<BeeAtlasPublicationLog> rows = List.of(new BeeAtlasPublicationLog());
        when(repository.findByArtifactTypeAndArtifactUidOrderByPublishedAtAscIdAsc(
                "structurizr-architecture", "MAPIC")).thenReturn(rows);

        assertThat(service.findHistory("structurizr-architecture", "MAPIC")).isSameAs(rows);
        verify(repository).findByArtifactTypeAndArtifactUidOrderByPublishedAtAscIdAsc(
                "structurizr-architecture", "MAPIC");
    }

    @Test
    @DisplayName("findLatestInBranch делегирует в repository")
    void findLatestInBranchDelegatesToRepository() {
        BeeAtlasPublicationLog row = new BeeAtlasPublicationLog();
        when(repository.findLatestInBranch("structurizr-architecture", "MAPIC", "develop"))
                .thenReturn(java.util.Optional.of(row));

        assertThat(service.findLatestInBranch("structurizr-architecture", "MAPIC", "develop"))
                .contains(row);
        verify(repository).findLatestInBranch("structurizr-architecture", "MAPIC", "develop");
    }
}
