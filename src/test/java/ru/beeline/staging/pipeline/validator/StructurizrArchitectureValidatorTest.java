package ru.beeline.staging.pipeline.validator;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.client.ArchitectGraphClient;
import ru.beeline.staging.dto.notice.ValidateResult;
import ru.beeline.staging.pipeline.StageContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StructurizrArchitectureValidatorTest {

    private ArchitectGraphClient architectGraphClient;
    private StructurizrArchitectureValidator validator;

    @BeforeEach
    void setUp() {
        architectGraphClient = mock(ArchitectGraphClient.class);
        validator = new StructurizrArchitectureValidator(architectGraphClient);
    }

    private StageContext contextWithDocId(long docId) {
        ObjectNode payload = JsonNodeFactory.instance.objectNode().put("docId", docId);
        return new StageContext(1L, "structurizr-architecture", "beeatlas-ui", "main", payload);
    }

    private void givenGraphResponse(String workspaceCmdb) {
        ArchitectGraphClient.WorkspaceValidation response = new ArchitectGraphClient.WorkspaceValidation();
        response.setValid(true);
        response.setWorkspaceCmdb(workspaceCmdb);
        when(architectGraphClient.validateWorkspace(1042L)).thenReturn(response);
    }

    @Test
    @DisplayName("workspaceCmdb в другом регистре, чем мнемоника, проходит")
    void caseInsensitiveCmdbMatchPasses() {
        givenGraphResponse("mapic ");

        ValidateResult result = validator.validate("MAPIC", "{}", contextWithDocId(1042));

        assertThat(result.notices()).isEmpty();
    }

    @Test
    @DisplayName("workspaceCmdb другой мнемоники роняет валидатор с мнемоникой и workspaceCmdb в сообщении")
    void differentCmdbFails() {
        givenGraphResponse("OTHER");

        assertThatThrownBy(() -> validator.validate("MAPIC", "{}", contextWithDocId(1042)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MAPIC")
                .hasMessageContaining("OTHER");
    }

    @Test
    @DisplayName("Не-200 графа пробрасывается с message графа")
    void graphErrorPropagated() {
        when(architectGraphClient.validateWorkspace(1042L))
                .thenThrow(new IllegalStateException("В файле отсутствует описание Model"));

        assertThatThrownBy(() -> validator.validate("MAPIC", "{}", contextWithDocId(1042)))
                .hasMessageContaining("В файле отсутствует описание Model");
    }
}
