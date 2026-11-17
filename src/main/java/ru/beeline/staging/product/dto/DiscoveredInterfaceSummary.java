/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.product.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

/**
 * Обнаруженный интерфейс продукта (fdm-products, {@code GET /api/v2/product/{cmdb}/interface/{source}}).
 *
 * <p>Используется миграцией {@code source_metric} для поиска discovered-интерфейсов, у которых
 * {@code source_metric} ещё не заполнен (SFDM-4402). Идентичность неизменна в рамках продукта:
 * {@code externalId} = {@code <interface_code>.<container_code>}.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class DiscoveredInterfaceSummary {
    private Long id;
    private String externalId;
    private String name;
}
