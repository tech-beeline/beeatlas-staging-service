/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.dto.e2e;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * Контекст паузы прогона structurizr-sequence (SFDM-4236): что уйдёт в fdm-products после apply.
 * Это показ перед подтверждением, а не запись в product. connectionOperationId выводится и тогда,
 * когда он null: сопоставление не найдено или неоднозначно.
 */
public record StructurizrSequencePauseContext(String alias, Long docId, List<Diagram> diagrams) {

    public record Diagram(String key, String name, List<Method> methods) {
    }

    public record Method(String type, String name, String productAlias,
                         @JsonInclude(JsonInclude.Include.ALWAYS) Integer connectionOperationId) {
    }
}
