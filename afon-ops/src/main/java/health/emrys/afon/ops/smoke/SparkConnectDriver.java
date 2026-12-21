package health.emrys.afon.ops.smoke;

import health.emrys.afon.ops.kube.KubeClient;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.models.V1Pod;
import io.kubernetes.client.openapi.models.V1PodCondition;
import io.kubernetes.client.openapi.models.V1PodStatus;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static health.emrys.afon.cdk.configs.SparkWorkloads.SPARK_CONNECTOR_NAME;
import static health.emrys.afon.ops.smoke.config.SmokeConfig.KUBERNETES_NAMESPACE;
import static health.emrys.afon.ops.smoke.config.SmokeConfig.SPARK_CONNECTOR_POD;
import static java.lang.String.format;

/**
 * Checks that the driver of Spark Connect is running before a smoke test port-forwards to it: with no pod, or one that is not
 * running, eg still waiting to be scheduled, each connection is refused, which the Spark client retries for a long time, saying
 * nothing of why there is no driver.
 */
final class SparkConnectDriver {

    private SparkConnectDriver() {
    }

    /**
     * @throws IllegalStateException if there is no running driver pod, saying what the pod and the {@code SparkApplication} say
     */
    static void requireRunning(KubeClient client) throws ApiException {
        Optional<V1Pod> pod = client.pod(KUBERNETES_NAMESPACE, SPARK_CONNECTOR_POD);
        if (pod.isEmpty()) {
            throw new IllegalStateException(format("There is no Spark Connect driver pod %s/%s.%n%s",
                                                   KUBERNETES_NAMESPACE, SPARK_CONNECTOR_POD, describeApplication(client)));
        }
        V1PodStatus status = pod.get().getStatus();
        String      phase  = status == null ? null : status.getPhase();
        if (!"Running".equals(phase)) {
            throw new IllegalStateException(format("The Spark Connect driver pod %s/%s is not Running but %s.%s%n%s",
                                                   KUBERNETES_NAMESPACE, SPARK_CONNECTOR_POD, phase, describeConditions(status),
                                                   describeApplication(client)));
        }
    }

    /** What the pod's conditions say now, which is where the scheduler says why it cannot place it. */
    private static String describeConditions(V1PodStatus status) {
        StringBuilder description = new StringBuilder();
        if (status != null && status.getConditions() != null) {
            for (V1PodCondition condition : status.getConditions()) {
                if (condition.getMessage() != null) {
                    description.append(format("%n  %s: %s", condition.getType(), condition.getMessage()));
                }
            }
        }
        return description.toString();
    }

    private static String describeApplication(KubeClient client) {
        Optional<Map<?, ?>> application;
        try {
            application = client.customResource("spark.apache.org", "v1", KUBERNETES_NAMESPACE, "sparkapplications", SPARK_CONNECTOR_NAME);
        } catch (ApiException e) {
            return format("Its SparkApplication %s could not be read: %s", SPARK_CONNECTOR_NAME, e.getMessage());
        }
        if (application.isEmpty()) {
            return format("There is no SparkApplication %s either", SPARK_CONNECTOR_NAME);
        }
        Map<?, ?> status  = asMap(application.get().get("status"));
        Map<?, ?> history = asMap(status.get("stateTransitionHistory"));
        // keyed by the number of the transition, as a string
        List<Map<?, ?>> states = history.entrySet().stream()
                                        .sorted(Comparator.comparingLong(e -> Long.parseLong(String.valueOf(e.getKey()))))
                                        .<Map<?, ?>>map(e -> asMap(e.getValue()))
                                        .toList();
        if (states.isEmpty()) {
            return format("SparkApplication %s has no state history, so has the operator seen it?", SPARK_CONNECTOR_NAME);
        }
        StringBuilder description = new StringBuilder(format("SparkApplication %s went through:", SPARK_CONNECTOR_NAME));
        states.forEach(state -> describe(state, description));
        return description.toString();
    }

    /** Appends the state, with what the driver pod's conditions said then, which is where the scheduler says why it could not place it. */
    private static void describe(Map<?, ?> state, StringBuilder description) {
        description.append(format("%n  %s %s %s", text(state, "lastTransitionTime"), text(state, "currentStateSummary"), text(state, "message")));
        if (asMap(state.get("lastObservedDriverStatus")).get("conditions") instanceof List<?> conditions) {
            conditions.stream()
                      .map(SparkConnectDriver::asMap)
                      .filter(condition -> !text(condition, "message").isEmpty())
                      .forEach(condition -> description.append(format("%n    %s: %s", text(condition, "type"), text(condition, "message"))));
        }
    }

    private static Map<?, ?> asMap(Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    private static String text(Map<?, ?> map, String key) {
        Object value = map.get(key);
        return value == null ? "" : value.toString();
    }
}
