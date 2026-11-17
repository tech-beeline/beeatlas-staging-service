package ru.beeline.staging.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import ru.beeline.staging.product.dto.SourceMetricDto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.http.HttpMethod.PUT;

class SourceMetricClientTest {

    private static final String BASE_URL = "http://fdm-products:8080";
    private static final String URL = BASE_URL + "/api/v1/source-metric";

    @Test
    @DisplayName("GET /api/v1/source-metric маппится в SourceMetricDto")
    void fetchesSourceMetrics() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {
                  "products":   [{"id": 1, "alias": "beeatlas", "sourceMetric": "https://grafana/d/abc/x"}],
                  "containers": [{"id": 2, "code": "billing",  "sourceMetric": "https://grafana/d/def/y"}],
                  "interfaces": [{"id": 3, "code": "pay-api",  "sourceMetric": "https://grafana/d/ghi/z"}]
                }
                """, MediaType.APPLICATION_JSON));

        SourceMetricDto result = new SourceMetricClient(restTemplate, BASE_URL + "/").fetchAll();

        assertThat(result.getProducts()).hasSize(1);
        assertThat(result.getProducts().get(0).getAlias()).isEqualTo("beeatlas");
        assertThat(result.getProducts().get(0).getSourceMetric()).isEqualTo("https://grafana/d/abc/x");
        assertThat(result.getContainers().get(0).getCode()).isEqualTo("billing");
        assertThat(result.getInterfaces().get(0).getCode()).isEqualTo("pay-api");
        server.verify();
    }

    @Test
    @DisplayName("GET /api/v1/source-metric маппит секцию discoveredInterfaces")
    void fetchesDiscoveredInterfaces() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {
                  "discoveredInterfaces": [{
                    "id": 10,
                    "externalId": "ext_callbcallbackrich.ext_1cretailprod.1cretail",
                    "name": "CallBCallBackRich",
                    "source": "MAPIC",
                    "productAlias": "1CRETAIL",
                    "sourceMetric": "https://grafana.example/d/abc/dashboard"
                  }]
                }
                """, MediaType.APPLICATION_JSON));

        SourceMetricDto result = new SourceMetricClient(restTemplate, BASE_URL).fetchAll();

        assertThat(result.getDiscoveredInterfaces()).singleElement().satisfies(discovered -> {
            assertThat(discovered.getId()).isEqualTo(10L);
            assertThat(discovered.getExternalId()).isEqualTo("ext_callbcallbackrich.ext_1cretailprod.1cretail");
            assertThat(discovered.getName()).isEqualTo("CallBCallBackRich");
            assertThat(discovered.getSource()).isEqualTo("MAPIC");
            assertThat(discovered.getProductAlias()).isEqualTo("1CRETAIL");
            assertThat(discovered.getSourceMetric()).isEqualTo("https://grafana.example/d/abc/dashboard");
        });
        server.verify();
    }

    @Test
    @DisplayName("PUT /api/v1/source-metric передаёт entity/id и тело sourceMetric")
    void updatesSourceMetric() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo(URL + "?entity=product&id=42"))
                .andExpect(method(PUT))
                .andExpect(content().json("{\"sourceMetric\":\"https://grafana/d/abc/x\"}"))
                .andRespond(withSuccess());

        new SourceMetricClient(restTemplate, BASE_URL).updateSourceMetric("product", 42L, "https://grafana/d/abc/x");

        server.verify();
    }

    @Test
    @DisplayName("Ошибка fdm-products выбрасывает IllegalStateException")
    void failsOnHttpError() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo(URL)).andRespond(withStatus(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR));
        SourceMetricClient client = new SourceMetricClient(restTemplate, BASE_URL);

        assertThatThrownBy(client::fetchAll)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Failed to fetch source metrics");
        server.verify();
    }
}
