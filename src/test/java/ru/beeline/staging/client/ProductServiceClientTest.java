package ru.beeline.staging.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import ru.beeline.staging.product.dto.ContainerByCodeSummary;
import ru.beeline.staging.product.dto.ProductAliasSummary;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ProductServiceClientTest {

    private static final String BASE_URL = "http://fdm-products/";

    private final RestTemplate restTemplate = new RestTemplate();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
    private final ProductServiceClient client = new ProductServiceClient(restTemplate, BASE_URL);

    @Test
    @DisplayName("Мнемоника с пробелом уходит в by-aliases закодированной один раз")
    void encodesAliasWithSpaceOnce() {
        server.expect(requestTo("http://fdm-products/api/v1/product/by-aliases"
                        + "?aliases=fdmshowcaseapp&aliases=corporate%20mail%20system"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":319,\"alias\":\"corporate mail system\",\"name\":\"CMS\"}]",
                        MediaType.APPLICATION_JSON));

        List<ProductAliasSummary> products = client.getByAliases(List.of("fdmshowcaseapp", "corporate mail system"));

        server.verify();
        assertThat(products).extracting(ProductAliasSummary::getAlias).containsExactly("corporate mail system");
    }

    @Test
    @DisplayName("Код контейнера с пробелом уходит в by-codes закодированным один раз")
    void encodesContainerCodeWithSpaceOnce() {
        server.expect(requestTo("http://fdm-products/api/v1/container/by-codes?codes=idm%202.0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        List<ContainerByCodeSummary> containers = client.getContainersByCodes(List.of("idm 2.0"));

        server.verify();
        assertThat(containers).isEmpty();
    }

    @Test
    @DisplayName("Путь операции с пробелом в поиске операции не кодируется дважды")
    void encodesOperationPathOnce() {
        server.expect(requestTo("http://fdm-products/api/v1/operation?path=/api/v1/qa%20probe&type=GET"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        client.searchOperation("/api/v1/qa probe", "GET");

        server.verify();
    }
}
