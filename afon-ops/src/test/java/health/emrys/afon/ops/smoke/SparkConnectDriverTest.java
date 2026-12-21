package health.emrys.afon.ops.smoke;

import health.emrys.afon.ops.kube.KubeClient;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.models.V1Pod;
import io.kubernetes.client.openapi.models.V1PodCondition;
import io.kubernetes.client.openapi.models.V1PodStatus;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static health.emrys.afon.ops.smoke.config.SmokeConfig.SPARK_CONNECTOR_POD;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SparkConnectDriverTest {

    private final KubeClient client = mock(KubeClient.class);

    private void applicationIs(Optional<Map<?, ?>> application) throws ApiException {
        when(client.customResource(anyString(), anyString(), anyString(), anyString(), anyString())).thenReturn(application);
    }

    private void podIs(V1PodStatus status) throws ApiException {
        when(client.pod("default", SPARK_CONNECTOR_POD)).thenReturn(Optional.of(new V1Pod().status(status)));
    }

    @Test
    void passesWhenTheDriverPodIsRunning() throws ApiException {
        podIs(new V1PodStatus().phase("Running"));

        assertThatCode(() -> SparkConnectDriver.requireRunning(client)).doesNotThrowAnyException();
    }

    @Test
    void failsSayingWhatTheApplicationWentThroughInOrderAndWhatTheSchedulerSaid() throws ApiException {
        applicationIs(Optional.of(Map.of("status", Map.of("stateTransitionHistory", Map.of(
            "10", Map.of("currentStateSummary", "ResourceReleased"),
            "2", Map.of("currentStateSummary", "DriverStartTimedOut",
                        "message", "Driver did not start in time",
                        "lastObservedDriverStatus", Map.of("conditions", List.of(
                            Map.of("type", "PodScheduled", "message", "0/2 nodes are available: 1 Insufficient cpu")))))))));

        assertThatThrownBy(() -> SparkConnectDriver.requireRunning(client))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("There is no Spark Connect driver pod default/" + SPARK_CONNECTOR_POD)
            .hasMessageContaining("PodScheduled: 0/2 nodes are available: 1 Insufficient cpu")
            .hasMessageMatching("(?s).*DriverStartTimedOut Driver did not start in time.*ResourceReleased.*");
    }

    @Test
    void failsWhenTheDriverPodIsNotRunningSayingWhatTheSchedulerSaid() throws ApiException {
        podIs(new V1PodStatus().phase("Pending").addConditionsItem(
            new V1PodCondition().type("PodScheduled").message("0/2 nodes are available: 1 Insufficient cpu")));
        applicationIs(Optional.of(Map.of("status", Map.of("stateTransitionHistory", Map.of(
            "0", Map.of("currentStateSummary", "DriverRequested"))))));

        assertThatThrownBy(() -> SparkConnectDriver.requireRunning(client))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("is not Running but Pending")
            .hasMessageContaining("PodScheduled: 0/2 nodes are available: 1 Insufficient cpu")
            .hasMessageContaining("DriverRequested");
    }

    @Test
    void failsWhenThereIsNoApplicationEither() throws ApiException {
        applicationIs(Optional.empty());

        assertThatThrownBy(() -> SparkConnectDriver.requireRunning(client))
            .hasMessageContaining("There is no SparkApplication spark-connector either");
    }

    @Test
    void stillFailsForTheMissingPodWhenTheApplicationCannotBeRead() throws ApiException {
        when(client.customResource(anyString(), anyString(), anyString(), anyString(), anyString())).thenThrow(new ApiException("forbidden"));

        assertThatThrownBy(() -> SparkConnectDriver.requireRunning(client))
            .hasMessageContaining("There is no Spark Connect driver pod")
            .hasMessageContaining("could not be read");
    }
}
