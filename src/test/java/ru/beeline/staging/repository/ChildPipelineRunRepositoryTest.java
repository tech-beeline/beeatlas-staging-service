package ru.beeline.staging.repository;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import ru.beeline.staging.dto.rundetails.ChildPipelineRunPage;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChildPipelineRunRepositoryTest {

    private static final long SCAN_ID = 3039804L;

    @Test
    @DisplayName("Дети скана берутся и по last_seen_scan_run_id, и по снимку child_run_ids — старый скан не пустой")
    void childRunsIncludeScanSnapshot() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(2L);
        ChildPipelineRunRepository repository = new ChildPipelineRunRepository(jdbc);

        ChildPipelineRunPage page = repository.findChildRuns(SCAN_ID, "failed", null, 50, 0);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), args.capture());
        assertThat(sql.getValue()).contains("sa2.last_seen_scan_run_id=?").contains("scan.child_run_ids");
        assertThat(Arrays.asList(args.getValue()))
                .containsExactly(SCAN_ID, SCAN_ID, "failed", "failed", null, null, null, 50, 0);
        assertThat(page.totalCount()).isEqualTo(2L);
    }
}
