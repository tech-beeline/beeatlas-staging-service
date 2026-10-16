/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.manual;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.beeline.staging.repository.PipelineRunRepository;

@Component
public class E2ePlantUmlManualOperations extends ApplyOrDeclineManualOperations {

    public static final String ARTIFACT_TYPE = "e2e-plantuml";

    public E2ePlantUmlManualOperations(PipelineRunRepository pipelineRunRepository, ObjectMapper objectMapper) {
        super(pipelineRunRepository, objectMapper);
    }

    @Override
    public String artifactType() {
        return ARTIFACT_TYPE;
    }
}
