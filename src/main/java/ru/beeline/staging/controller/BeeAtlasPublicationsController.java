package ru.beeline.staging.controller;

import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.beeline.staging.domain.BeeAtlasPublicationLog;
import ru.beeline.staging.dto.beeatlas.BeeAtlasMergeRequest;
import ru.beeline.staging.dto.beeatlas.BeeAtlasPublicationResponse;
import ru.beeline.staging.service.BeeAtlasMergeService;
import ru.beeline.staging.service.BeeAtlasPublicationLogService;
import ru.beeline.staging.utils.Constant;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

@RestController
@RequestMapping("/api/v1/beeatlas")
@RequiredArgsConstructor
public class BeeAtlasPublicationsController {

    private static final String UNSUPPORTED_ARTIFACT_TYPE =
            "Тип артефакта не поддерживает историю публикаций";
    private static final String MISSING_ARTIFACT_UID =
            "Не передан идентификатор артефакта";

    private static final Set<String> SUPPORTED_TYPES = Set.of(
            "structurizr-architecture",
            "usecase");

    private final BeeAtlasPublicationLogService publicationLogService;
    private final BeeAtlasMergeService mergeService;

    @GetMapping(value = "/publications", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "История публикаций артефакта в BeeAtlas")
    public ResponseEntity<?> listPublications(
            @RequestParam(required = false) String artifactType,
            @RequestParam(required = false) String artifactUid) {

        if (artifactType == null || artifactType.isBlank() || !SUPPORTED_TYPES.contains(artifactType)) {
            return ResponseEntity.badRequest().body(Map.of("errorMessage", UNSUPPORTED_ARTIFACT_TYPE));
        }
        if (artifactUid == null || artifactUid.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("errorMessage", MISSING_ARTIFACT_UID));
        }

        List<BeeAtlasPublicationResponse> history = publicationLogService
                .findHistory(artifactType, artifactUid)
                .stream()
                .map(this::toResponse)
                .toList();
        return ResponseEntity.ok(history);
    }

    @PostMapping(value = "/merge", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Мердж публикации артефакта из ветки-источника в ветку назначения")
    public ResponseEntity<?> merge(
            @RequestBody(required = false) BeeAtlasMergeRequest request,
            @RequestHeader(value = Constant.USER_ID_HEADER, required = false) Integer userId) throws Exception {
        try {
            return ResponseEntity.ok(mergeService.merge(request, userId));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("errorMessage", e.getMessage()));
        } catch (NoSuchElementException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("errorMessage", e.getMessage()));
        }
    }

    private BeeAtlasPublicationResponse toResponse(BeeAtlasPublicationLog entry) {
        return new BeeAtlasPublicationResponse(
                entry.getId(),
                entry.getPipelineRunId(),
                entry.getArtifactType(),
                entry.getArtifactUid(),
                blankToNull(entry.getSourceBranch()),
                entry.getTargetBranch(),
                entry.getCreatedByUserId(),
                entry.getPublishedAt(),
                entry.getRawDataRefId());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
