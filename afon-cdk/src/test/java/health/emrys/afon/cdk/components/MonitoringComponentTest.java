package health.emrys.afon.cdk.components;

import health.emrys.afon.cdk.LogStorage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MonitoringComponentTest {

    private final LogStorage s3 = new LogStorage("S3", "s3", """
        type: s3
        bucketNames:
          chunks: logs
        s3:
          region: eu-west-2
        """);

    @Test
    void lokiKeepsItsLogsInTheStorageOfThePlatform() {
        String values = MonitoringComponent.lokiValues(s3, "polaris-emrys");

        assertThat(values).contains("""
              storage:
                type: s3
                bucketNames:
                  chunks: logs
                s3:
                  region: eu-west-2
              schemaConfig:
            """);
        assertThat(values).contains("object_store: s3").contains("so the S3 layout").contains("durable state is in S3.");
    }

    @Test
    void lokiKeepsItsIndexInTheDirectoryOfItsCluster() {
        assertThat(MonitoringComponent.lokiValues(s3, "polaris-emrys")).contains("path_prefix: polaris-emrys/index/\n");
    }

    @Test
    void lokiNamesTheStorageServiceOfAnyCloud() {
        String values = MonitoringComponent.lokiValues(new LogStorage("Azure Blob Storage", "azure", "type: azure\n"), "polaris-emrys");

        assertThat(values).contains("type: azure\n  schemaConfig:").contains("object_store: azure")
                          .contains("durable state is in Azure Blob Storage.")
                          .doesNotContain("S3");
    }

    @Test
    void lokiIsGivenTheExtraValuesOfTheStorageAfterItsOwn() {
        LogStorage gcs = new LogStorage("GCS", "gcs", "type: gcs\n", "loki:\n  rulerConfig: {}\n");

        assertThat(MonitoringComponent.lokiValuesOf(gcs, "polaris-emrys")).containsExactly(MonitoringComponent.lokiValues(gcs, "polaris-emrys"), "loki:\n  rulerConfig: {}\n");
        assertThat(MonitoringComponent.lokiValuesOf(s3, "polaris-emrys")).containsExactly(MonitoringComponent.lokiValues(s3, "polaris-emrys"));
    }

    @Test
    void aPodMonitorScrapesTheNamedPortOfThePodsOfTheApp() {
        String values = MonitoringComponent.additionalPodMonitorsValues(List.of(MonitoringComponent.POLARIS_MONITOR));

        assertThat(values).startsWith("prometheus:\n  additionalPodMonitors:\n").contains("""
                - name: polaris
                  selector:
                    matchLabels:
                      app: polaris
                  namespaceSelector:
                    matchNames:
                      - default
                  podMetricsEndpoints:
                    - port: management
                      interval: 30s
                      path: /q/metrics
            """);
    }

    @Test
    void promtailSendsTheClusterNameAsTenant() {
        assertThat(MonitoringComponent.promtailValues("full-emrys-cluster", "S3"))
            .contains("tenant_id: full-emrys-cluster")
            .contains("top-level S3 directory");
        assertThat(MonitoringComponent.grafanaLokiDatasourceValues("full-emrys-cluster"))
            .contains("httpHeaderValue1: full-emrys-cluster");
    }
}
