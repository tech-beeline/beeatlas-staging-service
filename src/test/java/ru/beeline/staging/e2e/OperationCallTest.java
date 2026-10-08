package ru.beeline.staging.e2e;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class OperationCallTest {

    @ParameterizedTest(name = "{0} → {1} {2}")
    @DisplayName("Тип — HTTP-глагол, SOAP или gRPC без учёта регистра, имя — следующее за ним слово")
    @CsvSource(delimiter = '|', value = {
            "GET /api/v1/order                    | GET    | /api/v1/order",
            "post /orders                         | POST   | /orders",
            "Создаёт заказ PUT /orders/{id} и ждёт | PUT    | /orders/{id}",
            "SOAP getBalance                      | SOAP   | getBalance",
            "Вызов soap BillingService.charge     | SOAP   | BillingService.charge",
            "gRPC ProfileService/GetProfile       | gRPC   | ProfileService/GetProfile",
            "запрос GRPC catalog.Search по id     | gRPC   | catalog.Search",
            "POST reconciliation-note             | POST   | reconciliation-note"
    })
    void recognizesTypeAndName(String label, String type, String name) {
        OperationCall call = OperationCall.parse(label);

        assertThat(call.type()).isEqualTo(type);
        assertThat(call.name()).isEqualTo(name);
        assertThat(call.unknown()).isFalse();
    }

    @Test
    @DisplayName("Берётся первое по тексту вхождение типа")
    void takesTheFirstOccurrence() {
        OperationCall call = OperationCall.parse("grpc Orders/Create затем GET /status");

        assertThat(call.type()).isEqualTo("gRPC");
        assertThat(call.name()).isEqualTo("Orders/Create");
    }

    @ParameterizedTest
    @DisplayName("Тип не выделяется из части слова и без имени после пробела")
    @CsvSource(delimiter = '|', value = {
            "Открывает форму",
            "SOAP-запрос в биллинг",
            "getSoapResponse",
            "Отправляет SOAP",
            "grpcurl ProfileService"
    })
    void fallsBackToUnknown(String label) {
        OperationCall call = OperationCall.parse(label);

        assertThat(call.type()).isEqualTo(OperationCall.UNKNOWN_TYPE);
        assertThat(call.name()).isEqualTo(label);
        assertThat(call.unknown()).isTrue();
    }

    @Test
    @DisplayName("Для нераспознанного вызова имя — всё описание без краевых пробелов, не длиннее 255 символов")
    void truncatesTheUnknownName() {
        OperationCall call = OperationCall.parse("  получает справочник " + "я".repeat(300));

        assertThat(call.name()).hasSize(255).startsWith("получает справочник");
    }
}
