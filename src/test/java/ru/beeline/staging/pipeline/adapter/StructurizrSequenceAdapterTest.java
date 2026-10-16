package ru.beeline.staging.pipeline.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.client.DocumentServiceClient;
import ru.beeline.staging.pipeline.StageContext;
import ru.beeline.staging.repository.RawDataRefRepository;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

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

class StructurizrSequenceAdapterTest {

    private static final String WORKSPACE = "{\"model\":{},\"views\":{}}";

    private DocumentServiceClient documentServiceClient;
    private RawDataRefRepository rawDataRefRepository;
    private StructurizrSequenceAdapter adapter;

    @BeforeEach
    void setUp() {
        documentServiceClient = mock(DocumentServiceClient.class);
        rawDataRefRepository = mock(RawDataRefRepository.class);
        adapter = new StructurizrSequenceAdapter(documentServiceClient, rawDataRefRepository);
    }

    @Test
    @DisplayName("Workspace берётся из document-service по payload.docId и пишется в raw_data_refs как json")
    void loadsWorkspaceFromDocumentService() throws Exception {
        when(documentServiceClient.fetchContent(42L)).thenReturn(WORKSPACE);
        RawDataRefRepository.UpsertResult upsert = mock(RawDataRefRepository.UpsertResult.class);
        when(upsert.getId()).thenReturn(7L);
        when(upsert.getInserted()).thenReturn(true);
        when(rawDataRefRepository.upsertByContentHash(anyString(), anyString(), anyString(), anyString(), any(),
                anyString(), anyLong())).thenReturn(upsert);

        Map<String, Object> result = adapter.load("CHECKOUT", "12", context("{\"docId\": 42}"));

        assertThat(result).containsEntry("rawDataRefId", 7L);
        verify(rawDataRefRepository).upsertByContentHash(eq("CHECKOUT"), eq("structurizr-sequence"), eq("beeatlas-ui"),
                eq("json"), eq(WORKSPACE.getBytes(StandardCharsets.UTF_8)), anyString(), eq((long) WORKSPACE.length()));
    }

    @Test
    @DisplayName("Пустое тело документа роняет стадию, raw_data_refs не пишется")
    void failsOnEmptyDocument() throws Exception {
        when(documentServiceClient.fetchContent(42L)).thenReturn("  ");

        assertThatThrownBy(() -> adapter.load("CHECKOUT", "12", context("{\"docId\": 42}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("empty");
        verify(rawDataRefRepository, never()).upsertByContentHash(anyString(), anyString(), anyString(), anyString(),
                any(), anyString(), anyLong());
    }

    @Test
    @DisplayName("Адаптер не ходит в Structurizr и в список продуктов fdm-products")
    void doesNotCallStructurizrOrProductList() {
        assertThat(Arrays.stream(StructurizrSequenceAdapter.class.getDeclaredFields())
                .map(field -> field.getType().getSimpleName()))
                .doesNotContain("RestTemplate", "ProductServiceClient");
        verify(documentServiceClient, never()).fetchContent(anyLong());
    }

    private static StageContext context(String payloadJson) throws Exception {
        return new StageContext(1L, "structurizr-sequence", "beeatlas-ui", "main",
                new ObjectMapper().readTree(payloadJson));
    }
}
