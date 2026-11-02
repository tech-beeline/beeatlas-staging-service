package ru.beeline.staging.pipeline.saver;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.beeline.staging.domain.canonical.MetricQueryTemplate;
import ru.beeline.staging.domain.canonical.MetricQueryTemplateVersion;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.pipeline.transformer.MetricTemplate;
import ru.beeline.staging.repository.canonical.MetricQueryTemplateRepository;
import ru.beeline.staging.repository.canonical.MetricQueryTemplateVersionRepository;
import ru.beeline.staging.service.ArtifactNoticeService;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MetricQueryTemplateMatchServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private MetricQueryTemplateRepository templateRepository;
    private MetricQueryTemplateVersionRepository versionRepository;
    private ArtifactNoticeService noticeService;
    private MetricQueryTemplateMatchService service;

    @BeforeEach
    void setUp() {
        templateRepository = mock(MetricQueryTemplateRepository.class);
        versionRepository = mock(MetricQueryTemplateVersionRepository.class);
        noticeService = mock(ArtifactNoticeService.class);
        service = new MetricQueryTemplateMatchService(templateRepository, versionRepository, noticeService, objectMapper);
        when(versionRepository.save(any(MetricQueryTemplateVersion.class))).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    @DisplayName("Новый uid: find-or-create + notice created, версия актуальна")
    void createsTemplateAndVersion() throws Exception {
        when(templateRepository.findByUid("uid-1")).thenReturn(Optional.empty());
        when(templateRepository.save(any(MetricQueryTemplate.class))).thenAnswer(call -> {
            MetricQueryTemplate entity = call.getArgument(0);
            entity.setId(100L);
            return entity;
        });
        when(noticeService.saveNotices(anyLong(), anyList())).thenReturn(List.of(notice(
                "match.metric_query_template.created", 77L)));

        MetricQueryTemplateVersion version = service.matchOrCreate(
                "uid-1", "product", "1.0", templates(), 42L, 7L);

        verify(versionRepository).clearCurrentFlag(100L);
        assertThat(version.getMetricQueryTemplateId()).isEqualTo(100L);
        assertThat(version.isCurrent()).isTrue();
        assertThat(version.getBatchId()).isEqualTo(7L);
        assertThat(version.getMatchNoticeId()).isEqualTo(5L);
        assertThat(version.getRawDataContextId()).isEqualTo(77L);
        assertThat(version.getJsonData()).contains("total_rate");

        ArgumentCaptor<List<ArtifactNotice>> captor = ArgumentCaptor.forClass(List.class);
        verify(noticeService).saveNotices(eq(42L), captor.capture());
        assertThat(captor.getValue()).extracting(ArtifactNotice::code)
                .containsExactly("match.metric_query_template.created");
    }

    @Test
    @DisplayName("Существующий uid: повторный create не выполняется, notice matched_by_uid")
    void matchesExistingTemplate() throws Exception {
        MetricQueryTemplate existing = new MetricQueryTemplate();
        existing.setId(100L);
        existing.setUid("uid-1");
        when(templateRepository.findByUid("uid-1")).thenReturn(Optional.of(existing));
        when(noticeService.saveNotices(anyLong(), anyList())).thenReturn(List.of(notice(
                "match.metric_query_template.matched_by_uid", 77L)));

        service.matchOrCreate("uid-1", "product", "1.0", templates(), 42L, 7L);

        verify(templateRepository, never()).save(any(MetricQueryTemplate.class));
        verify(noticeService).saveNotices(anyLong(), anyList());
    }

    private List<MetricTemplate> templates() throws Exception {
        return List.of(new MetricTemplate("total_rate", objectMapper.readTree("{\"refId\":\"B\"}")));
    }

    private ArtifactNotice notice(String code, Long rawDataContextId) {
        return new ArtifactNotice(5L, 1L, code, "info", "match", 42L, "metric_query_template",
                "uid-1", null, code, null, null, rawDataContextId, null, null);
    }
}
