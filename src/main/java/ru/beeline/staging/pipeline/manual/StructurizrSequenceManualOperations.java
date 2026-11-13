/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.manual;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.repository.PipelineRunRepository;

/**
 * SFDM-4236: после saver прогон structurizr-sequence встаёт на паузу, как e2e-plantuml. apply продолжает
 * publisher, decline завершает прогон без публикации. Если dynamic view у продукта нет — пауза не нужна,
 * прогон идёт к publisher и завершается без публикации.
 *
 * <p>SFDM-4268: контекст паузы — alias, branch, docId и все sequence прогона с деревом вызовов; в каждом узле
 * match метода с архитектурной операцией. Его пишет transformer в draft_json, здесь он только читается.
 */
@Slf4j
@Component
public class StructurizrSequenceManualOperations extends ApplyOrDeclineManualOperations {

    public static final String ARTIFACT_TYPE = "structurizr-sequence";

    private final PipelineRunRepository pipelineRunRepository;

    public StructurizrSequenceManualOperations(PipelineRunRepository pipelineRunRepository,
                                               ObjectMapper objectMapper) {
        super(pipelineRunRepository, objectMapper);
        this.pipelineRunRepository = pipelineRunRepository;
    }

    @Override
    public String artifactType() {
        return ARTIFACT_TYPE;
    }

    @Override
    public JsonNode pauseContext(Long runId) {
        String draftJson = pipelineRunRepository.findById(runId).map(PipelineRun::getDraftJson).orElse(null);
        if (draftJson == null || draftJson.isBlank()) {
            log.warn("У запуска {} structurizr-sequence пустой draft_json — контекст паузы пуст", runId);
            return null;
        }
        return super.pauseContext(runId);
    }

    /**
     * Без dynamic view нет сценариев для подтверждения — пауза не нужна, прогон идёт к publisher
     * и завершается без публикации в fdm-products.
     */
    @Override
    public boolean pauseRequired(Long runId) {
        JsonNode context = pauseContext(runId);
        if (context == null || !context.isObject()) {
            return false;
        }
        JsonNode sequences = context.get("sequences");
        return sequences != null && sequences.isArray() && !sequences.isEmpty();
    }
}
