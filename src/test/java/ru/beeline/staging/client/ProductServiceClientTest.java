/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import ru.beeline.staging.product.dto.ProductInterfaceSummary;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ProductServiceClientTest {

    private static final String BASE_URL = "http://fdm-products:8080";

    @Test
    @DisplayName("GET /api/v1/product/{alias}/interface/arch возвращает интерфейсы")
    void listsProductInterfaces() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo(BASE_URL + "/api/v1/product/beeatlas/interface/arch"))
                .andRespond(withSuccess("""
                        [
                          {"id": 30, "code": "pay-api", "name": "Pay API"},
                          {"id": 31, "code": "billing-api", "name": "Billing API"}
                        ]
                        """, MediaType.APPLICATION_JSON));

        List<ProductInterfaceSummary> result = new ProductServiceClient(restTemplate, BASE_URL)
                .listInterfacesByProduct("beeatlas");

        assertThat(result).extracting(ProductInterfaceSummary::getId).containsExactly(30, 31);
        assertThat(result).extracting(ProductInterfaceSummary::getCode)
                .containsExactly("pay-api", "billing-api");
        server.verify();
    }
}
