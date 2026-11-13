package ru.beeline.staging.pipeline.validator;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.beeline.staging.dto.notice.ArtifactNotice;
import ru.beeline.staging.dto.notice.ValidateResult;
import ru.beeline.staging.pipeline.StageContext;

import static org.assertj.core.api.Assertions.assertThat;

class StructurizrSequenceValidatorTest {

    private static final String WORKSPACE = """
            {"model": {"properties": {"workspace_cmdb": " Checkout "},
                       "softwareSystems": [{"id": "2", "name": "Checkout", "properties": {"cmdb": " Checkout "}}]},
             "views": {"dynamicViews": [%s]}}
            """;
    private static final String TARGET_VIEW = """
            {"key": "checkout", "elementId": "2", "relationships": [{"id": "r1", "order": "1"}]}""";

    private final StructurizrSequenceValidator validator = new StructurizrSequenceValidator(new ObjectMapper());

    @Test
    @DisplayName("workspace_cmdb совпадает с artifactUid после trim и без учёта регистра — валидация проходит")
    void acceptsMatchingCmdb() throws Exception {
        ValidateResult result = validator.validate("CHECKOUT", WORKSPACE.formatted(TARGET_VIEW), StageContext.empty());

        assertThat(result.notices()).filteredOn(n -> "error".equals(n.level())).isEmpty();
    }

    @Test
    @DisplayName("Чужой workspace_cmdb — ошибка валидации")
    void rejectsForeignWorkspace() throws Exception {
        ValidateResult result = validator.validate("PAYMENTS", WORKSPACE.formatted(TARGET_VIEW), StageContext.empty());

        assertThat(result.notices()).extracting(ArtifactNotice::code, ArtifactNotice::level)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(
                        StructurizrSequenceValidator.CMDB_MISMATCH, "error"));
    }

    @Test
    @DisplayName("Нет dynamic view целевой системы — warning, прогон не падает")
    void warnsWhenWorkspaceHasNoTargetDynamicViews() throws Exception {
        ValidateResult result = validator.validate("CHECKOUT", WORKSPACE.formatted("""
                {"key": "other", "elementId": "9", "relationships": []}"""), StageContext.empty());

        assertThat(result.notices()).filteredOn(n -> "error".equals(n.level())).isEmpty();
        assertThat(result.notices()).extracting(ArtifactNotice::code, ArtifactNotice::level)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(
                        StructurizrSequenceValidator.NO_DYNAMIC_VIEWS, "warning"));
    }

    @Test
    @DisplayName("Нет model/views или workspace_cmdb, документ не JSON — ошибка валидации")
    void rejectsBrokenWorkspace() throws Exception {
        assertThat(validator.validate("CHECKOUT", "{\"model\": {}}", StageContext.empty()).notices())
                .extracting(ArtifactNotice::code).containsExactly(StructurizrSequenceValidator.STRUCTURAL_MISSING_FIELD);
        assertThat(validator.validate("CHECKOUT", "{\"model\": {}, \"views\": {}}", StageContext.empty()).notices())
                .extracting(ArtifactNotice::code).containsExactly(StructurizrSequenceValidator.MISSING_CMDB);
        assertThat(validator.validate("CHECKOUT", "@startuml", StageContext.empty()).notices())
                .extracting(ArtifactNotice::code).containsExactly(StructurizrSequenceValidator.INVALID_JSON);
    }
}
