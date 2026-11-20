/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.dto.e2e;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.List;

/**
 * Контекст паузы прогона structurizr-sequence (SFDM-4268): все sequence прогона и дерево вызовов каждой.
 * Это показ перед подтверждением, а не запись в product. Поля со значением null выводятся всегда.
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record StructurizrSequencePauseContext(String alias, String branch, Long docId, List<Sequence> sequences) {

    public static final String MATCHED = E2ePlantUmlPauseContext.MATCHED;
    public static final String NOT_FOUND = E2ePlantUmlPauseContext.NOT_FOUND;
    public static final String SKIPPED = E2ePlantUmlPauseContext.SKIPPED;

    /** Одна dynamic view: uid — key диаграммы, calls — корневые вызовы в порядке прохода. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Sequence(String uid, String name, String description, List<Call> calls) {
    }

    /**
     * Узел дерева: вызов, попавший в operation_relations. order — номер среди детей родительского узла с нуля,
     * productAlias — продукт
     * получателя на диаграмме, calls — вызовы, сделанные, пока этот узел был активной операцией получателя.
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Call(Integer order, String type, String name, String productAlias, Match match, List<Call> calls) {

        public Call(Integer order, String type, String name, String productAlias, Match match) {
            this(order, type, name, productAlias, match, new ArrayList<>());
        }
    }

    /** Сопоставление метода с архитектурной операцией — те же поля, что match у e2e-plantuml. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Match(String status, Integer connectionOperationId, String operationName, String operationType,
                        String interfaceCode, String interfaceName, String containerCode, String containerName,
                        String productAlias, String productName) {

        public static Match of(String status) {
            return new Match(status, null, null, null, null, null, null, null, null, null);
        }
    }
}
