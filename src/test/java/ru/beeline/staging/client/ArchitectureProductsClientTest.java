package ru.beeline.staging.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ArchitectureProductsClientTest {

    private static final String BASE_URL = "http://fdm-products";

    private final RestTemplate restTemplate = new RestTemplate();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
    private final ArchitectureProductsClient client =
            new ArchitectureProductsClient(restTemplate, BASE_URL, 0, 0);

    @Test
    @DisplayName("Alias с пробелом уходит в PUT relations закодированным один раз")
    void encodesProductCodeWithSpaceOnce() {
        server.expect(requestTo("http://fdm-products/api/v1/product/loyalty%20processing/relations"
                        + "?branch=main&source=pipeline"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withSuccess("{\"message\":\"ok\"}", MediaType.APPLICATION_JSON));

        ArchitectureProductsClient.RelationsPublishResult result =
                client.putProductRelations("loyalty processing", "main", List.of());

        server.verify();
        assertThat(result.statusCode()).isEqualTo(200);
    }
}
