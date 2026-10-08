/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.manual;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.beeline.staging.domain.PipelineRun;
import ru.beeline.staging.domain.canonical.OperationVersion;
import ru.beeline.staging.dto.e2e.E2ePlantUmlPauseContext;
import ru.beeline.staging.dto.usecase.UseCaseDraft;
import ru.beeline.staging.repository.UseCaseCanonicalRepository.StepRow;
import ru.beeline.staging.repository.UseCaseCanonicalRepository.UseCaseVersionRow;

import java.util.List;

public final class UseCaseReviewFixture {

    public static final long RUN_ID = 42L;
    public static final long RAW_DATA_REF_ID = 420L;
    public static final long USECASE_VERSION_ID = 10L;
    public static final String UID = "UC-PAY";

    public static final String MATCHED_OPERATION_JSON = "{\"operationId\":123,\"name\":\"/api/v1/payments\",\"type\":\"POST\","
            + "\"interfaceCode\":\"payments-api\",\"containerCode\":\"payments\",\"productAlias\":\"BC-2\"}";

    private UseCaseReviewFixture() {
    }

    public static PipelineRun run(ObjectMapper objectMapper) throws Exception {
        PipelineRun run = new PipelineRun();
        run.setId(RUN_ID);
        run.setArtifactType("usecase");
        run.setArtifactUid(UID);
        run.setRawDataRefId(RAW_DATA_REF_ID);
        run.setStatus("awaiting_review");
        run.setDraftJson(objectMapper.writeValueAsString(draft()));
        return run;
    }

    public static UseCaseVersionRow version() {
        return new UseCaseVersionRow(USECASE_VERSION_ID, 1L, UID, "Оплата заказа", "PRJ-1", "main",
                "{\"bi_step_code\":\"BI-12\"}");
    }

    public static UseCaseDraft draft() {
        return new UseCaseDraft(
                new UseCaseDraft.Header(UID, "Оплата заказа", "BI-12", "PRJ-1", "main"),
                List.of(
                        new UseCaseDraft.Participant("front", "front.BC-1", true, "BC-1", "Витрина"),
                        new UseCaseDraft.Participant("pay", "pay.BC-2", true, "BC-2", "Payments"),
                        new UseCaseDraft.Participant("crm", "CRM", false, null, null)),
                List.of(
                        new UseCaseDraft.Operation("O-01", "pay", "POST", "/api/v1/payments", false, "BC-2",
                                "5f1c2a90", "op-payments", new E2ePlantUmlPauseContext.Match("matched", 123,
                                "/api/v1/payments", "POST", "payments-api", "Payments API", "payments", "Payments",
                                "BC-2", "Payments"), null, List.of("P-01", "P-04"), 4567L),
                        new UseCaseDraft.Operation("O-02", "pay", "POST", "/api/v1/refunds", false, "BC-2",
                                "8d0e77b1", "op-refunds", E2ePlantUmlPauseContext.Match.of("not_found"),
                                "Операция POST /api/v1/refunds не найдена в архитектуре продукта BC-2",
                                List.of("P-02"), 4570L),
                        new UseCaseDraft.Operation("O-03", "crm", "POST", "/api/v1/clients/notify", false, null,
                                null, null, E2ePlantUmlPauseContext.Match.of("not_found"),
                                "Участник 'crm' не найден в CMDB — сторона вызова не определена",
                                List.of("P-03"), null),
                        new UseCaseDraft.Operation("O-04", "pay", "GET", "/api/v1/payments/{id}/receipt", false,
                                "BC-2", "b72f0c11", "op-receipt", E2ePlantUmlPauseContext.Match.of("not_found"),
                                "Операция GET /api/v1/payments/{id}/receipt не найдена в архитектуре продукта BC-2",
                                List.of("P-05"), 4571L)),
                List.of(
                        new UseCaseDraft.Step("P-01", 1, "main", "action", "POST /api/v1/payments", "front", "pay",
                                "O-01", 890L, null),
                        new UseCaseDraft.Step("P-02", 2, "main", "action", "POST /api/v1/refunds", "front", "pay",
                                "O-02", 891L, null),
                        new UseCaseDraft.Step("P-03", 3, "main", "action", "POST /api/v1/clients/notify", "pay", "crm",
                                "O-03", 892L, "O-02"),
                        new UseCaseDraft.Step("P-04", 4, "alternative", "condition", "POST /api/v1/payments", "front",
                                "pay", "O-01", 893L, null),
                        new UseCaseDraft.Step("P-05", 5, "main", "action", "GET /api/v1/payments/{id}/receipt", "front",
                                "pay", "O-04", 894L, null)));
    }

    public static List<StepRow> steps() {
        return List.of(
                paymentsStep(890L, "P-01", 1, "confirmed", MATCHED_OPERATION_JSON),
                new StepRow(891L, "P-02", "POST /api/v1/refunds", 2, "main", null, "action",
                        "{\"reason\":\"Операция POST /api/v1/refunds не найдена в архитектуре продукта BC-2\"}",
                        4570L, "/api/v1/refunds", "POST", null, null, "8d0e77b1", "BC-2", "BC-2",
                        "POST /api/v1/refunds", "Payments"),
                new StepRow(892L, "P-03", "POST /api/v1/clients/notify", 3, "main", null, "action",
                        "{\"reason\":\"Участник 'crm' не найден в CMDB — сторона вызова не определена\"}",
                        null, null, null, null, null, null, null, null, null, null),
                paymentsStep(893L, "P-04", 4, "confirmed", MATCHED_OPERATION_JSON),
                new StepRow(894L, "P-05", "GET /api/v1/payments/{id}/receipt", 5, "main", "planned", "action", "{}",
                        4571L, "/api/v1/payments/{id}/receipt", "GET", null, null, "b72f0c11", "BC-2", "BC-2",
                        "GET /api/v1/payments/{id}/receipt", "Payments"));
    }

    public static StepRow paymentsStep(Long id, String partId, int seq, String callStatus, String matchedOperationJson) {
        return new StepRow(id, partId, "POST /api/v1/payments", seq, partId.equals("P-04") ? "alternative" : "main",
                callStatus, partId.equals("P-04") ? "condition" : "action", "{\"operation_code\":\"/api/v1/payments\"}",
                4567L, "/api/v1/payments", "POST", 123, matchedOperationJson, "5f1c2a90", "BC-2", "BC-2",
                "POST /api/v1/payments", "Payments");
    }

    public static OperationVersion operationVersion(Long id, Integer connectionOperationId, String jsonData) {
        OperationVersion version = new OperationVersion();
        version.setId(id);
        version.setConnectionOperationId(connectionOperationId);
        version.setConnectionInterfaceId(connectionOperationId == null ? null : 7);
        version.setJsonData(jsonData);
        return version;
    }
}
