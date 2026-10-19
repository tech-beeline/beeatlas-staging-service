/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.manual;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.beeline.staging.repository.PipelineRunRepository;

/**
 * SFDM-4236: после saver прогон structurizr-sequence встаёт на паузу, как e2e-plantuml. Контекст паузы —
 * alias, docId и методы каждой диаграммы с connectionOperationId. apply продолжает publisher,
 * decline завершает прогон без публикации.
 */
@Component
public class StructurizrSequenceManualOperations extends ApplyOrDeclineManualOperations {

    public static final String ARTIFACT_TYPE = "structurizr-sequence";

    public StructurizrSequenceManualOperations(PipelineRunRepository pipelineRunRepository,
                                               ObjectMapper objectMapper) {
        super(pipelineRunRepository, objectMapper);
    }

    @Override
    public String artifactType() {
        return ARTIFACT_TYPE;
    }
}
