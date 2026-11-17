/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.migration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.beeline.staging.client.ProductServiceClient;
import ru.beeline.staging.client.SourceMetricClient;
import ru.beeline.staging.product.dto.ContainerByCodeSummary;
import ru.beeline.staging.product.dto.ContainerMetricDto;
import ru.beeline.staging.product.dto.ContainerWithInterfacesSummary;
import ru.beeline.staging.product.dto.DiscoveredInterfaceMetricDto;
import ru.beeline.staging.product.dto.DiscoveredInterfaceSummary;
import ru.beeline.staging.product.dto.InterfaceMetricDto;
import ru.beeline.staging.product.dto.ProductAliasSummary;
import ru.beeline.staging.product.dto.ProductInterfaceSummary;
import ru.beeline.staging.product.dto.ProductMetricDto;
import ru.beeline.staging.product.dto.ProductSummary;
import ru.beeline.staging.product.dto.SourceMetricDto;
import ru.beeline.staging.sparx.SparxSourceMetricRepository;
import ru.beeline.staging.sparx.dto.SourceMetricRow;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SourceMetricMigrationServiceTest {

    private static final String URL_PRODUCT = "https://grafana.example/d/prod-uid/product";
    private static final String URL_SECOND_PRODUCT = "https://grafana.example/d/prod2-uid/product";
    private static final String URL_CONTAINER = "https://grafana.example/d/cont-uid/container";
    private static final String URL_INTERFACE = "https://grafana.example/d-solo/iface-uid/interface";

    @TempDir
    Path tempDir;

    private final SparxSourceMetricRepository sparxRepository = mock(SparxSourceMetricRepository.class);
    private final SourceMetricClient sourceMetricClient = mock(SourceMetricClient.class);
    private final ProductServiceClient productServiceClient = mock(ProductServiceClient.class);

    private SourceMetricMigrationService service() {
        return service(tempDir.resolve("reports").toString());
    }

    private SourceMetricMigrationService service(String reportDir) {
        return new SourceMetricMigrationService(sparxRepository, sourceMetricClient, productServiceClient,
                new ObjectMapper().findAndRegisterModules(), reportDir);
    }

    @Test
    @DisplayName("Переносит product/container/interface, возвращает успешный отчёт и файлы")
    void migratesSupportedEntities() {
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, "beeatlas", "softwareSystem", null, URL_PRODUCT),
                row(2, "billing.beeatlas", "C4_Container", null, URL_CONTAINER),
                row(3, "pay-api.billing.beeatlas", null, "Interface", URL_INTERFACE),
                row(4, "legacy", null, "Class", "https://grafana.example/d/legacy/x")));

        when(sourceMetricClient.fetchAll()).thenReturn(empty(), afterMigration());
        when(productServiceClient.getByAliases(anyList())).thenReturn(List.of(productAlias(10, "beeatlas")));
        when(productServiceClient.listProducts()).thenReturn(List.of(product("beeatlas")));
        when(productServiceClient.listContainersByProduct("beeatlas"))
                .thenReturn(List.of(containerWithInterfaces(20, "billing", 30, "pay-api")));

        SourceMetricMigrationReport report = service().migrate(false);

        assertThat(report.isSuccessful()).isTrue();
        assertThat(report.isCurrentStateAvailable()).isTrue();
        assertThat(report.getErrors()).isEmpty();
        assertThat(report.getSummary())
                .containsEntry("totalEaObjects", 4)
                .containsEntry("create", 3)
                .containsEntry("success", 3)
                .containsEntry("failed", 0)
                .containsEntry("skipped", 1)
                .containsEntry("errors", 0)
                .containsEntry("applied", 3)
                .containsEntry("verifyMismatch", 0);

        verify(sourceMetricClient).updateSourceMetric("product", 10L, URL_PRODUCT);
        verify(sourceMetricClient).updateSourceMetric("container", 20L, URL_CONTAINER);
        verify(sourceMetricClient).updateSourceMetric("interface", 30L, URL_INTERFACE);
        assertThat(report.getItems()).filteredOn(item -> "SUCCESS".equals(item.getOutcome())).hasSize(3);
        assertThat(report.getItems()).filteredOn(item -> "SKIPPED".equals(item.getOutcome())).hasSize(1);
        assertThat(report.getSnapshotPath()).isNotNull();
        assertThat(report.getReportPath()).isNotNull();
        assertThat(report.getCsvPath()).isNotNull();
        assertThat(Files.exists(Path.of(report.getSnapshotPath()))).isTrue();
        assertThat(Files.exists(Path.of(report.getReportPath()))).isTrue();
        assertThat(Files.exists(Path.of(report.getCsvPath()))).isTrue();
    }

    @Test
    @DisplayName("dry-run не вызывает PUT, действия помечаются PLANNED")
    void dryRunDoesNotWrite() {
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, "beeatlas", "softwareSystem", null, URL_PRODUCT)));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.getByAliases(anyList())).thenReturn(List.of(productAlias(10, "beeatlas")));

        SourceMetricMigrationReport report = service().migrate(true);

        assertThat(report.isDryRun()).isTrue();
        assertThat(report.isSuccessful()).isTrue();
        assertThat(report.getSummary())
                .containsEntry("create", 1)
                .containsEntry("planned", 1)
                .containsEntry("applied", 0);
        assertThat(report.getItems()).allMatch(item -> !item.isApplied());
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("CREATE");
                    assertThat(item.getOutcome()).isEqualTo("PLANNED");
                    assertThat(item.isSuccess()).isFalse();
                });
        verify(sourceMetricClient, never()).updateSourceMetric(eq("product"), eq(10L), eq(URL_PRODUCT));
    }

    @Test
    @DisplayName("Перезаписывает существующее значение и сохраняет старое в отчёте")
    void overwritesExistingValue() {
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, "beeatlas", "softwareSystem", null, URL_PRODUCT)));
        when(sourceMetricClient.fetchAll()).thenReturn(
                current("beeatlas", "https://grafana.example/d/old/old"),
                afterMigration());
        when(productServiceClient.getByAliases(anyList())).thenReturn(List.of(productAlias(10, "beeatlas")));

        SourceMetricMigrationReport report = service().migrate(false);

        assertThat(report.getSummary())
                .containsEntry("overwrite", 1)
                .containsEntry("success", 1)
                .containsEntry("failed", 0)
                .containsEntry("applied", 1);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("OVERWRITE");
                    assertThat(item.getOutcome()).isEqualTo("SUCCESS");
                    assertThat(item.isSuccess()).isTrue();
                    assertThat(item.getOldValue()).isEqualTo("https://grafana.example/d/old/old");
                    assertThat(item.getNewValue()).isEqualTo(URL_PRODUCT);
                    assertThat(item.getVerified()).isTrue();
                });
    }

    @Test
    @DisplayName("Повторный запуск идемпотентен: совпадающее значение не пишется")
    void doesNotWriteEqualValue() {
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, "beeatlas", "softwareSystem", null, URL_PRODUCT)));
        when(sourceMetricClient.fetchAll()).thenReturn(current("beeatlas", URL_PRODUCT));
        when(productServiceClient.getByAliases(anyList())).thenReturn(List.of(productAlias(10, "beeatlas")));

        SourceMetricMigrationReport report = service().migrate(false);

        assertThat(report.isSuccessful()).isTrue();
        assertThat(report.getSummary())
                .containsEntry("unchanged", 1)
                .containsEntry("success", 1)
                .containsEntry("applied", 0);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("UNCHANGED");
                    assertThat(item.getOutcome()).isEqualTo("SUCCESS");
                });
        verify(sourceMetricClient, never()).updateSourceMetric(eq("product"), eq(10L), eq(URL_PRODUCT));
    }

    @Test
    @DisplayName("Невалидный URL пропускается с причиной")
    void skipsInvalidUrl() {
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, "beeatlas", "softwareSystem", null, "not-a-grafana-url")));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());

        SourceMetricMigrationReport report = service().migrate(true);

        assertThat(report.getSummary())
                .containsEntry("skipInvalidUrl", 1)
                .containsEntry("skipped", 1)
                .containsEntry("applied", 0);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("SKIP_INVALID_URL");
                    assertThat(item.getOutcome()).isEqualTo("SKIPPED");
                    assertThat(item.getReason()).contains("Grafana");
                });
    }

    @Test
    @DisplayName("Повторяющийся GUID-интерфейс в нескольких продуктах fdm-products даёт конфликт")
    void detectsAmbiguousTarget() {
        String guid = "{51E9F1DE-A82E-4ac5-BB1A-9A6C5D90BF41}";
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, guid, null, "Interface", URL_INTERFACE)));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.listProducts()).thenReturn(List.of(product("product-one"), product("product-two")));
        when(productServiceClient.listInterfacesByProduct("product-one"))
                .thenReturn(List.of(interfaceSummary(30, guid)));
        when(productServiceClient.listInterfacesByProduct("product-two"))
                .thenReturn(List.of(interfaceSummary(31, guid)));

        SourceMetricMigrationReport report = service().migrate(true);

        assertThat(report.getSummary()).containsEntry("skipConflict", 1);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("SKIP_CONFLICT");
                    assertThat(item.getOutcome()).isEqualTo("SKIPPED");
                    assertThat(item.getReason()).contains("multiple fdm-products entities");
                });
    }

    @Test
    @DisplayName("Дубли объектов EA с одинаковым URL: один применяется, второй помечается")
    void deduplicatesSameUrl() {
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, "beeatlas", "softwareSystem", null, URL_PRODUCT),
                row(2, "beeatlas", "softwareSystem", null, URL_PRODUCT)));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.getByAliases(anyList())).thenReturn(List.of(productAlias(10, "beeatlas")));

        SourceMetricMigrationReport report = service().migrate(true);

        assertThat(report.getSummary())
                .containsEntry("create", 1)
                .containsEntry("skipDuplicate", 1);
        assertThat(report.getItems()).filteredOn(item -> "SKIP_DUPLICATE".equals(item.getStatus()))
                .singleElement()
                .satisfies(item -> assertThat(item.getReason()).contains("primary object_id=1"));
    }

    @Test
    @DisplayName("Ошибка чтения Sparx EA возвращается в отчёте, без исключения")
    void returnsReportWhenSparxUnavailable() {
        when(sparxRepository.findAll()).thenThrow(new IllegalStateException("sparx down"));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());

        SourceMetricMigrationReport report = service().migrate(false);

        assertThat(report.isSuccessful()).isFalse();
        assertThat(report.getItems()).isEmpty();
        assertThat(report.getErrors()).singleElement()
                .satisfies(error -> {
                    assertThat(error.getStage()).isEqualTo("SPARX_READ");
                    assertThat(error.getMessage()).contains("sparx down");
                });
    }

    @Test
    @DisplayName("Недоступность текущих значений пропускает записи и возвращает отчёт")
    void skipsWritesWhenCurrentStateUnavailable() {
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, "beeatlas", "softwareSystem", null, URL_PRODUCT)));
        when(sourceMetricClient.fetchAll()).thenThrow(new IllegalStateException("fdm-products down"));

        SourceMetricMigrationReport report = service().migrate(false);

        assertThat(report.isSuccessful()).isFalse();
        assertThat(report.isCurrentStateAvailable()).isFalse();
        assertThat(report.getSnapshotPath()).isNull();
        assertThat(report.getErrors()).singleElement()
                .satisfies(error -> assertThat(error.getStage()).isEqualTo("CURRENT_STATE_READ"));
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("SKIP_CURRENT_STATE_UNAVAILABLE");
                    assertThat(item.getOutcome()).isEqualTo("SKIPPED");
                    assertThat(item.getReason()).contains("current source_metric state is unavailable");
                });
        verify(sourceMetricClient, never()).updateSourceMetric(anyString(), anyLong(), anyString());
        verify(productServiceClient, never()).getByAliases(anyList());
    }

    @Test
    @DisplayName("Ошибка lookup продуктов не мешает обработке остальных уровней")
    void continuesWhenProductLookupFails() {
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, "beeatlas", "softwareSystem", null, URL_PRODUCT),
                row(2, "billing.beeatlas", "C4_Container", null, URL_CONTAINER)));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.listProducts()).thenReturn(List.of(product("beeatlas")));
        when(productServiceClient.getByAliases(anyList())).thenThrow(new IllegalStateException("lookup down"));
        when(productServiceClient.listContainersByProduct("beeatlas"))
                .thenReturn(List.of(containerWithInterfaces(20, "billing", 30, "unused")));

        SourceMetricMigrationReport report = service().migrate(true);

        assertThat(report.isSuccessful()).isFalse();
        assertThat(report.getErrors()).anySatisfy(error ->
                assertThat(error.getStage()).isEqualTo("PRODUCT_LOOKUP"));
        assertThat(report.getItems()).filteredOn(item -> "SKIP_LOOKUP_FAILED".equals(item.getStatus()))
                .singleElement()
                .satisfies(item -> assertThat(item.getLevel()).isEqualTo("product"));
        assertThat(report.getItems()).filteredOn(item -> "PLANNED".equals(item.getOutcome()))
                .singleElement()
                .satisfies(item -> assertThat(item.getLevel()).isEqualTo("container"));
    }

    @Test
    @DisplayName("Ошибка lookup одного продукта не блокирует интерфейсы другого продукта")
    void continuesWhenOneInterfaceLookupFails() {
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, "iface-one.container-one.product-one", null, "Interface", URL_INTERFACE),
                row(2, "iface-two.container-two.product-two", null, "Interface", URL_INTERFACE)));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.listProducts()).thenReturn(List.of(product("product-one"), product("product-two")));
        when(productServiceClient.listContainersByProduct("product-one"))
                .thenThrow(new IllegalStateException("container lookup down"));
        when(productServiceClient.listContainersByProduct("product-two"))
                .thenReturn(List.of(containerWithInterfaces(20, "container-two", 30, "iface-two")));

        SourceMetricMigrationReport report = service().migrate(true);

        assertThat(report.isSuccessful()).isFalse();
        assertThat(report.getErrors()).anySatisfy(error ->
                assertThat(error.getStage()).isEqualTo("INTERFACE_LOOKUP"));
        assertThat(report.getItems()).filteredOn(item -> "SKIP_LOOKUP_FAILED".equals(item.getStatus()))
                .singleElement()
                .satisfies(item -> assertThat(item.getUid()).isEqualTo("iface-one.container-one.product-one"));
        assertThat(report.getItems()).filteredOn(item -> "PLANNED".equals(item.getOutcome()))
                .singleElement()
                .satisfies(item -> assertThat(item.getUid()).isEqualTo("iface-two.container-two.product-two"));
    }

    @Test
    @DisplayName("Одинаковый interface code в разных контейнерах разрешается по container code")
    void resolvesInterfaceByContainer() {
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, "rnc_interface_external_balance_transfer.rnc_api_facade.rnc",
                        null, "Interface", URL_INTERFACE),
                row(2, "rnc_interface_external_balance_transfer.rnc_kafka_facade.rnc",
                        null, "Interface", URL_INTERFACE)));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.listProducts()).thenReturn(List.of(product("rnc")));
        when(productServiceClient.listContainersByProduct("rnc")).thenReturn(List.of(
                containerWithInterfaces(4113, "rnc_api_facade", 3453,
                        "rnc_interface_external_balance_transfer"),
                containerWithInterfaces(4112, "rnc_kafka_facade", 3451,
                        "rnc_interface_external_balance_transfer")));

        SourceMetricMigrationReport report = service().migrate(true);

        assertThat(report.getSummary())
                .containsEntry("create", 2)
                .containsEntry("skipConflict", 0);
        assertThat(report.getItems()).filteredOn(item -> "CREATE".equals(item.getStatus()))
                .extracting(SourceMetricMigrationItem::getTargetId)
                .containsExactlyInAnyOrder(3451L, 3453L);
    }

    @Test
    @DisplayName("GUID-интерфейс, совпадающий по URL с контейнером, получает SKIP_CROSS_LEVEL")
    void marksCrossLevelContainer() {
        String guid = "{F1C7C365-EBCE-4863-B98F-3CBB6A580500}";
        String url = "https://grafana.example/d/sapi/sapi";
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, guid, null, "Interface", url)));

        SourceMetricDto current = new SourceMetricDto();
        ContainerMetricDto container = new ContainerMetricDto();
        container.setId(4967L);
        container.setCode("sapi.comverse");
        container.setSourceMetric(url);
        current.setContainers(List.of(container));
        when(sourceMetricClient.fetchAll()).thenReturn(current);
        when(productServiceClient.listProducts()).thenReturn(List.of(product("comverse")));
        when(productServiceClient.listInterfacesByProduct("comverse")).thenReturn(List.of());

        SourceMetricMigrationReport report = service().migrate(true);

        assertThat(report.getSummary()).containsEntry("skipCrossLevel", 1);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("SKIP_CROSS_LEVEL");
                    assertThat(item.getReason()).contains("sapi.comverse");
                });
    }

    @Test
    @DisplayName("Текущий GUID-интерфейс не дублируется при добавлении current state")
    void guidCurrentTargetIsNotDuplicated() {
        String guid = "{9DA0D6E1-7953-49e9-A833-0CF7EF06D053}";
        String url = "https://grafana.example/d/abc/x";
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, guid, null, "Interface", url)));

        SourceMetricDto current = new SourceMetricDto();
        InterfaceMetricDto anInterface = new InterfaceMetricDto();
        anInterface.setId(6722L);
        anInterface.setCode(guid);
        anInterface.setSourceMetric(url);
        current.setInterfaces(List.of(anInterface));
        when(sourceMetricClient.fetchAll()).thenReturn(current);
        when(productServiceClient.listProducts()).thenReturn(List.of(product("cmd_on")));
        when(productServiceClient.listInterfacesByProduct("cmd_on"))
                .thenReturn(List.of(interfaceSummary(6722, guid)));

        SourceMetricMigrationReport report = service().migrate(true);

        assertThat(report.getSummary())
                .containsEntry("unchanged", 1)
                .containsEntry("skipConflict", 0);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("UNCHANGED");
                    assertThat(item.getTargetId()).isEqualTo(6722L);
                });
    }

    @Test
    @DisplayName("Ошибка PUT по одной сущности не останавливает миграцию остальных")
    void continuesWhenOneWriteFails() {
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, "beeatlas", "softwareSystem", null, URL_PRODUCT),
                row(2, "second", "softwareSystem", null, URL_SECOND_PRODUCT)));
        when(sourceMetricClient.fetchAll()).thenReturn(empty(), afterSecondProduct());
        when(productServiceClient.getByAliases(anyList()))
                .thenReturn(List.of(productAlias(10, "beeatlas"), productAlias(11, "second")));
        doThrow(new IllegalStateException("write down"))
                .doNothing()
                .when(sourceMetricClient).updateSourceMetric(anyString(), anyLong(), anyString());

        SourceMetricMigrationReport report = service().migrate(false);

        assertThat(report.isSuccessful()).isFalse();
        assertThat(report.getErrors()).anySatisfy(error -> {
            assertThat(error.getStage()).isEqualTo("WRITE");
            assertThat(error.getMessage()).contains("write down");
        });
        assertThat(report.getItems()).filteredOn(item -> "WRITE_FAILED".equals(item.getStatus()))
                .singleElement()
                .satisfies(item -> {
                    assertThat(item.getOutcome()).isEqualTo("FAILED");
                    assertThat(item.isSuccess()).isFalse();
                });
        assertThat(report.getItems()).filteredOn(item -> "SUCCESS".equals(item.getOutcome()))
                .singleElement()
                .satisfies(item -> assertThat(item.getUid()).isEqualTo("second"));
        assertThat(report.getSummary())
                .containsEntry("failed", 1)
                .containsEntry("success", 1)
                .containsEntry("applied", 1);
        verify(sourceMetricClient).updateSourceMetric("product", 10L, URL_PRODUCT);
        verify(sourceMetricClient).updateSourceMetric("product", 11L, URL_SECOND_PRODUCT);
    }

    @Test
    @DisplayName("Расхождение после записи фиксируется как FAILED")
    void reportsReconciliationMismatch() {
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, "beeatlas", "softwareSystem", null, URL_PRODUCT)));
        when(sourceMetricClient.fetchAll()).thenReturn(
                empty(),
                current("beeatlas", "https://grafana.example/d/other/other"));
        when(productServiceClient.getByAliases(anyList())).thenReturn(List.of(productAlias(10, "beeatlas")));

        SourceMetricMigrationReport report = service().migrate(false);

        assertThat(report.isSuccessful()).isFalse();
        assertThat(report.getSummary())
                .containsEntry("failed", 1)
                .containsEntry("verifyMismatch", 1);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getOutcome()).isEqualTo("FAILED");
                    assertThat(item.getVerified()).isFalse();
                    assertThat(item.getReason()).contains("verification failed");
                });
    }

    @Test
    @DisplayName("Ошибка снимка пропускает запись, но возвращает отчёт")
    void skipsWritesWhenSnapshotCannotBeWritten() throws Exception {
        Path blocker = tempDir.resolve("blocker");
        Files.writeString(blocker, "not a directory");

        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, "beeatlas", "softwareSystem", null, URL_PRODUCT)));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.getByAliases(anyList())).thenReturn(List.of(productAlias(10, "beeatlas")));

        SourceMetricMigrationReport report = service(blocker.toString()).migrate(false);

        assertThat(report.isSuccessful()).isFalse();
        assertThat(report.getErrors()).anySatisfy(error ->
                assertThat(error.getStage()).isEqualTo("REPORT_DIR"));
        assertThat(report.getSnapshotPath()).isNull();
        assertThat(report.getReportPath()).isNull();
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("SKIP_SNAPSHOT_FAILED");
                    assertThat(item.getOutcome()).isEqualTo("SKIPPED");
                });
        verify(sourceMetricClient, never()).updateSourceMetric(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("GUID-конфликт разрешается по EA context product")
    void resolvesGuidConflictByEaContextProduct() {
        String guid = "{E4812B95-F6BF-4d79-B2D5-0656DFF169BB}";
        SourceMetricRow eaRow = row(162217, guid, null, "Interface",
                "https://grafana.example/d/opensearch-inac?orgId=1");
        eaRow.setContextPackageName("CT.BILLING.FTTB");
        when(sparxRepository.findAll()).thenReturn(List.of(eaRow));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.listProducts()).thenReturn(List.of(
                product("ct.billing.fttb"), product("comverse")));
        when(productServiceClient.listInterfacesByProduct("ct.billing.fttb"))
                .thenReturn(List.of(interfaceSummary(6956, guid)));
        when(productServiceClient.listInterfacesByProduct("comverse"))
                .thenReturn(List.of(interfaceSummary(6731, guid)));
        when(productServiceClient.listContainersByProduct("ct.billing.fttb"))
                .thenReturn(List.of());

        SourceMetricMigrationReport report = service().migrate(true);

        assertThat(report.getSummary())
                .containsEntry("create", 1)
                .containsEntry("skipConflict", 0);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("CREATE");
                    assertThat(item.getTargetId()).isEqualTo(6956L);
                });
    }

    @Test
    @DisplayName("GUID без точного совпадения предлагает контейнер из EA context product")
    void marksCrossLevelByEaContextContainer() {
        String guid = "{51E9F1DE-A82E-4ac5-BB1A-9A6C5D90BF41}";
        SourceMetricRow eaRow = row(149084, guid, null, "Interface",
                "https://grafana.example/d/opensearch-usss?orgId=1");
        eaRow.setContextComponentName("USSS");
        when(sparxRepository.findAll()).thenReturn(List.of(eaRow));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.listProducts()).thenReturn(List.of(product("usss")));
        when(productServiceClient.listInterfacesByProduct("usss")).thenReturn(List.of());
        when(productServiceClient.listContainersByProduct("usss"))
                .thenReturn(List.of(containerWithInterfaces(4153, "ext_usss_apigateway")));

        SourceMetricMigrationReport report = service().migrate(true);

        assertThat(report.getSummary()).containsEntry("skipCrossLevel", 1);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("SKIP_CROSS_LEVEL");
                    assertThat(item.getTargetId()).isEqualTo(4153L);
                    assertThat(item.getReason()).contains("ext_usss_apigateway");
                });
    }

    @Test
    @DisplayName("При неоднозначном decomposed-коде предпочитается точное совпадение регистра")
    void prefersCaseSensitiveDecomposedInterface() {
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(291920, "scccd.sc-operations.sc", null, "Interface", URL_INTERFACE)));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.listProducts()).thenReturn(List.of(product("sc")));
        when(productServiceClient.listContainersByProduct("sc")).thenReturn(List.of(
                containerWithInterfaces(5000, "sc-operations",
                        interfaceSummary(4007, "scccd"),
                        interfaceSummary(3531, "scCCD"))));

        SourceMetricMigrationReport report = service().migrate(true);

        assertThat(report.getSummary())
                .containsEntry("create", 1)
                .containsEntry("skipConflict", 0);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("CREATE");
                    assertThat(item.getTargetId()).isEqualTo(4007L);
                });
    }

    @Test
    @DisplayName("Интерфейс без curated-сущности пишется в discovered_interface")
    void migratesInterfaceToDiscoveredInterface() {
        String url = "https://grafana.example/d/disc-iface/dashboard";
        String externalId = "ext_callbcallbackrich.ext_1cretailprod.1cretail";
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, externalId + ".1cretail", null, "Interface", url)));
        when(sourceMetricClient.fetchAll()).thenReturn(
                empty(),
                currentDiscovered(discoveredMetric(500, externalId, url)));
        when(productServiceClient.listProducts()).thenReturn(List.of(product("1cretail")));
        when(productServiceClient.listContainersByProduct("1cretail")).thenReturn(List.of());
        when(productServiceClient.listDiscoveredInterfaces("1cretail"))
                .thenReturn(List.of(discovered(500, externalId, "CallBCallBackRich")));

        SourceMetricMigrationReport report = service().migrate(false);

        verify(sourceMetricClient).updateSourceMetric("discovered-interface", 500L, url);
        verify(productServiceClient, times(1)).listDiscoveredInterfaces("1cretail");
        assertThat(report.getSummary())
                .containsEntry("targetDiscoveredInterface", 1)
                .containsEntry("createDiscoveredInterface", 1)
                .containsEntry("discoveredCatalog", 1)
                .containsEntry("discoveredProducts", 1)
                .containsEntry("success", 1)
                .containsEntry("applied", 1);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getLevel()).isEqualTo("interface");
                    assertThat(item.getTargetId()).isEqualTo(500L);
                    assertThat(item.getTargetType()).isEqualTo("discovered-interface");
                    assertThat(item.getStatus()).isEqualTo("CREATE");
                    assertThat(item.getVerified()).isTrue();
                });
    }

    @Test
    @DisplayName("Контейнер без curated-сущности наследует sourceMetric всем discovered-интерфейсам")
    void inheritsContainerMetricToDiscoveredInterfaces() {
        String url = "https://grafana.example/d/cont/dashboard";
        String containerCode = "ext_1cretailprod.1cretail";
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, containerCode + ".1cretail", "C4_Container", null, url)));
        when(sourceMetricClient.fetchAll()).thenReturn(
                empty(),
                currentDiscovered(
                        discoveredMetric(501, "iface_one." + containerCode, url),
                        discoveredMetric(502, "iface_two." + containerCode, url)));
        when(productServiceClient.listProducts()).thenReturn(List.of(product("1cretail")));
        when(productServiceClient.listContainersByProduct("1cretail")).thenReturn(List.of());
        when(productServiceClient.listDiscoveredInterfaces("1cretail")).thenReturn(List.of(
                discovered(501, "iface_one." + containerCode, "IfaceOne"),
                discovered(502, "iface_two." + containerCode, "IfaceTwo")));

        SourceMetricMigrationReport report = service().migrate(false);

        verify(sourceMetricClient).updateSourceMetric("discovered-interface", 501L, url);
        verify(sourceMetricClient).updateSourceMetric("discovered-interface", 502L, url);
        assertThat(report.getSummary())
                .containsEntry("targetDiscoveredInterface", 2)
                .containsEntry("createDiscoveredInterface", 2)
                .containsEntry("discoveredCatalog", 2)
                .containsEntry("success", 2)
                .containsEntry("applied", 2);
        assertThat(report.getItems()).hasSize(2)
                .allSatisfy(item -> {
                    assertThat(item.getLevel()).isEqualTo("container");
                    assertThat(item.getTargetType()).isEqualTo("discovered-interface");
                    assertThat(item.getStatus()).isEqualTo("CREATE");
                });
    }

    @Test
    @DisplayName("Совпадающее значение discovered-интерфейса не перезаписывается")
    void doesNotWriteEqualDiscoveredValue() {
        String url = "https://grafana.example/d/equal/dashboard";
        String externalId = "pay_api.billing.rmc";
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, externalId + ".rmc", null, "Interface", url)));
        when(sourceMetricClient.fetchAll())
                .thenReturn(currentDiscovered(discoveredMetric(700, externalId, url)));
        when(productServiceClient.listProducts()).thenReturn(List.of(product("rmc")));
        when(productServiceClient.listContainersByProduct("rmc")).thenReturn(List.of());
        when(productServiceClient.listDiscoveredInterfaces("rmc"))
                .thenReturn(List.of(discovered(700, externalId, "PayApi")));

        SourceMetricMigrationReport report = service().migrate(false);

        assertThat(report.getSummary())
                .containsEntry("unchanged", 1)
                .containsEntry("unchangedDiscoveredInterface", 1)
                .containsEntry("applied", 0);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("UNCHANGED");
                    assertThat(item.getOutcome()).isEqualTo("SUCCESS");
                    assertThat(item.getTargetType()).isEqualTo("discovered-interface");
                });
        verify(sourceMetricClient, never()).updateSourceMetric(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("Нет discovered-интерфейсов у продукта — объект пропускается без записи")
    void skipsWhenDiscoveredInterfacesNotFound() {
        String externalId = "ext_callbcallbackrich.ext_1cretailprod.1cretail";
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, externalId + ".1cretail", null, "Interface",
                        "https://grafana.example/d/disc-iface/dashboard")));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.listProducts()).thenReturn(List.of(product("1cretail")));
        when(productServiceClient.listContainersByProduct("1cretail")).thenReturn(List.of());
        when(productServiceClient.listDiscoveredInterfaces("1cretail")).thenReturn(List.of());

        SourceMetricMigrationReport report = service().migrate(false);

        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("SKIP_KEY_UNRESOLVED");
                    assertThat(item.getReason()).contains("container code is not found");
                });
        assertThat(report.getSummary()).containsEntry("discoveredCatalog", 0);
        verify(sourceMetricClient, never()).updateSourceMetric(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("Два discovered-интерфейса с одним externalId дают SKIP_CONFLICT")
    void conflictsOnDuplicateDiscoveredInterface() {
        String externalId = "ext_callbcallbackrich.ext_1cretailprod.1cretail";
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, externalId + ".1cretail", null, "Interface",
                        "https://grafana.example/d/disc-iface/dashboard")));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.listProducts()).thenReturn(List.of(product("1cretail")));
        when(productServiceClient.listContainersByProduct("1cretail")).thenReturn(List.of());
        when(productServiceClient.listDiscoveredInterfaces("1cretail")).thenReturn(List.of(
                discovered(500, externalId, "IfaceA"),
                discovered(501, externalId, "IfaceB")));

        SourceMetricMigrationReport report = service().migrate(false);

        assertThat(report.getSummary()).containsEntry("skipConflict", 1);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("SKIP_CONFLICT");
                    assertThat(item.getReason()).contains("multiple discovered interfaces");
                });
        verify(sourceMetricClient, never()).updateSourceMetric(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("dry-run планирует запись в discovered-интерфейс без PUT")
    void dryRunPlansDiscoveredTargets() {
        String externalId = "ext_callbcallbackrich.ext_1cretailprod.1cretail";
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, externalId + ".1cretail", null, "Interface",
                        "https://grafana.example/d/disc-iface/dashboard")));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.listProducts()).thenReturn(List.of(product("1cretail")));
        when(productServiceClient.listContainersByProduct("1cretail")).thenReturn(List.of());
        when(productServiceClient.listDiscoveredInterfaces("1cretail"))
                .thenReturn(List.of(discovered(500, externalId, "CallBCallBackRich")));

        SourceMetricMigrationReport report = service().migrate(true);

        assertThat(report.getSummary())
                .containsEntry("targetDiscoveredInterface", 1)
                .containsEntry("discoveredCatalog", 1)
                .containsEntry("planned", 1)
                .containsEntry("applied", 0);
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getOutcome()).isEqualTo("PLANNED");
                    assertThat(item.isApplied()).isFalse();
                    assertThat(item.getTargetType()).isEqualTo("discovered-interface");
                });
        verify(sourceMetricClient, never()).updateSourceMetric(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("Ошибка перечисления discovered-интерфейсов не прерывает миграцию")
    void reportsDiscoveredLookupFailure() {
        String externalId = "ext_callbcallbackrich.ext_1cretailprod.1cretail";
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, externalId + ".1cretail", null, "Interface",
                        "https://grafana.example/d/disc-iface/dashboard")));
        when(sourceMetricClient.fetchAll()).thenReturn(empty());
        when(productServiceClient.listProducts()).thenReturn(List.of(product("1cretail")));
        when(productServiceClient.listContainersByProduct("1cretail")).thenReturn(List.of());
        when(productServiceClient.listDiscoveredInterfaces("1cretail"))
                .thenThrow(new IllegalStateException("discovered lookup down"));

        SourceMetricMigrationReport report = service().migrate(false);

        assertThat(report.isSuccessful()).isFalse();
        assertThat(report.getErrors()).anySatisfy(error -> {
            assertThat(error.getStage()).isEqualTo("INTERFACE_LOOKUP");
            assertThat(error.getMessage()).contains("discovered lookup down");
        });
        assertThat(report.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getStatus()).isEqualTo("SKIP_LOOKUP_FAILED");
                    assertThat(item.getReason()).contains("discovered interface lookup failed");
                });
        verify(sourceMetricClient, never()).updateSourceMetric(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("Перечисление discovered-интерфейсов выполняется один раз на продукт")
    void looksUpDiscoveredInterfacesOncePerProduct() {
        String firstExternalId = "iface_one.billing.rmc";
        String secondExternalId = "iface_two.billing.rmc";
        when(sparxRepository.findAll()).thenReturn(List.of(
                row(1, firstExternalId + ".rmc", null, "Interface",
                        "https://grafana.example/d/first/dashboard"),
                row(2, secondExternalId + ".rmc", null, "Interface",
                        "https://grafana.example/d/second/dashboard")));
        when(sourceMetricClient.fetchAll()).thenReturn(empty(), empty(), empty());
        when(productServiceClient.listProducts()).thenReturn(List.of(product("rmc")));
        when(productServiceClient.listContainersByProduct("rmc")).thenReturn(List.of());
        when(productServiceClient.listDiscoveredInterfaces("rmc")).thenReturn(List.of(
                discovered(801, firstExternalId, "IfaceOne"),
                discovered(802, secondExternalId, "IfaceTwo")));

        service().migrate(false);

        verify(productServiceClient, times(1)).listDiscoveredInterfaces("rmc");
    }

    private SourceMetricRow row(long id, String uid, String stereotype, String objectType, String url) {
        return SourceMetricRow.builder()
                .objectId(id)
                .eaGuid("guid-" + id)
                .name("name-" + uid)
                .alias(uid)
                .stereotype(stereotype)
                .objectType(objectType)
                .uid(uid)
                .apiMetricTemplate(url)
                .build();
    }

    private ProductAliasSummary productAlias(int id, String alias) {
        ProductAliasSummary product = new ProductAliasSummary();
        product.setId(id);
        product.setAlias(alias);
        return product;
    }

    private ContainerByCodeSummary container(int id, String code) {
        ContainerByCodeSummary container = new ContainerByCodeSummary();
        container.setId(id);
        container.setCode(code);
        return container;
    }

    private ContainerWithInterfacesSummary containerWithInterfaces(int containerId, String containerCode,
                                                                   int interfaceId, String interfaceCode) {
        return containerWithInterfaces(containerId, containerCode,
                interfaceSummary(interfaceId, interfaceCode));
    }

    private ContainerWithInterfacesSummary containerWithInterfaces(int containerId, String containerCode,
                                                                   ProductInterfaceSummary... interfaces) {
        ContainerWithInterfacesSummary container = new ContainerWithInterfacesSummary();
        container.setId(containerId);
        container.setCode(containerCode);
        container.setInterfaces(List.of(interfaces));
        return container;
    }

    private ProductSummary product(String alias) {
        ProductSummary product = new ProductSummary();
        product.setAlias(alias);
        return product;
    }

    private ProductInterfaceSummary interfaceSummary(int id, String code) {
        ProductInterfaceSummary productInterface = new ProductInterfaceSummary();
        productInterface.setId(id);
        productInterface.setCode(code);
        return productInterface;
    }

    private DiscoveredInterfaceSummary discovered(long id, String externalId) {
        return discovered(id, externalId, "name-" + externalId);
    }

    private DiscoveredInterfaceSummary discovered(long id, String externalId, String name) {
        DiscoveredInterfaceSummary summary = new DiscoveredInterfaceSummary();
        summary.setId(id);
        summary.setExternalId(externalId);
        summary.setName(name);
        return summary;
    }

    private DiscoveredInterfaceMetricDto discoveredMetric(long id, String externalId, String url) {
        DiscoveredInterfaceMetricDto dto = new DiscoveredInterfaceMetricDto();
        dto.setId(id);
        dto.setExternalId(externalId);
        dto.setName("name-" + externalId);
        dto.setSource("SPARX");
        dto.setSourceMetric(url);
        return dto;
    }

    private SourceMetricDto currentDiscovered(DiscoveredInterfaceMetricDto... discovered) {
        SourceMetricDto dto = new SourceMetricDto();
        dto.setDiscoveredInterfaces(List.of(discovered));
        return dto;
    }

    private SourceMetricDto empty() {
        return new SourceMetricDto();
    }

    private SourceMetricDto afterMigration() {
        SourceMetricDto dto = new SourceMetricDto();

        ProductMetricDto product = new ProductMetricDto();
        product.setId(10L);
        product.setAlias("beeatlas");
        product.setSourceMetric(URL_PRODUCT);
        dto.setProducts(List.of(product));

        ContainerMetricDto container = new ContainerMetricDto();
        container.setId(20L);
        container.setCode("billing");
        container.setSourceMetric(URL_CONTAINER);
        dto.setContainers(List.of(container));

        InterfaceMetricDto iface = new InterfaceMetricDto();
        iface.setId(30L);
        iface.setCode("pay-api");
        iface.setSourceMetric(URL_INTERFACE);
        dto.setInterfaces(List.of(iface));

        return dto;
    }

    private SourceMetricDto afterSecondProduct() {
        SourceMetricDto dto = new SourceMetricDto();
        ProductMetricDto product = new ProductMetricDto();
        product.setId(11L);
        product.setAlias("second");
        product.setSourceMetric(URL_SECOND_PRODUCT);
        dto.setProducts(List.of(product));
        return dto;
    }

    private SourceMetricDto current(String alias, String url) {
        SourceMetricDto dto = new SourceMetricDto();
        ProductMetricDto product = new ProductMetricDto();
        product.setId(10L);
        product.setAlias(alias);
        product.setSourceMetric(url);
        dto.setProducts(List.of(product));
        return dto;
    }
}
