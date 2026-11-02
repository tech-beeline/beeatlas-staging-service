package ru.beeline.staging.grafana;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GrafanaClientTest {

    @Test
    @DisplayName("UID извлекается из полного URL дашборда")
    void extractsUidFromDashboardUrl() {
        assertThat(GrafanaClient.extractDashboardUid("https://grafana.example/d/abc123/dashboard"))
                .isEqualTo("abc123");
        assertThat(GrafanaClient.extractDashboardUid("https://grafana.example/d-solo/xyz789/panel"))
                .isEqualTo("xyz789");
    }

    @Test
    @DisplayName("URL без /d/<uid>/ отклоняется")
    void rejectsNonDashboardUrl() {
        assertThatThrownBy(() -> GrafanaClient.extractDashboardUid("https://grafana.example/foo"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Cannot extract Grafana dashboard uid");
    }
}
