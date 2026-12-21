package health.emrys.afon.ops.kube;

import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.models.V1Node;
import io.kubernetes.client.openapi.models.V1NodeCondition;
import io.kubernetes.client.util.ClientBuilder;
import io.kubernetes.client.util.KubeConfig;

import java.io.FileReader;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * Tells quickly whether a cluster can be acted on, eg before a {@code tofu destroy} that needs it to uninstall what runs in it: against a
 * cluster that cannot, that waits for ever, saying only {@code Still destroying...}.
 */
public class ClusterHealth {

    /** How long to wait for the API server, so that an unreachable cluster is found in seconds */
    static final Duration TIMEOUT = Duration.ofSeconds(15);

    @FunctionalInterface
    interface Nodes {
        List<V1Node> list() throws ApiException;
    }

    private ClusterHealth() {
    }

    /**
     * @return what is wrong with the cluster of the kube config, ie its API server cannot be reached or no node is ready and schedulable, or empty if
     * it can be acted on.  Whether the pods run, or can reach one another, is not checked.
     */
    public static Optional<String> problemOf(String kubeConfigPath) {
        try (FileReader reader = new FileReader(kubeConfigPath)) {
            ApiClient client = ClientBuilder.kubeconfig(KubeConfig.loadKubeConfig(reader)).build();
            client.setConnectTimeout((int) TIMEOUT.toMillis());
            client.setReadTimeout((int) TIMEOUT.toMillis());
            CoreV1Api api = new CoreV1Api(client);
            return problem(() -> api.listNode().execute().getItems());
        } catch (IOException e) {
            return Optional.of("its kube config " + kubeConfigPath + " cannot be read: " + e.getMessage());
        }
    }

    static Optional<String> problem(Nodes nodes) {
        List<V1Node> listed;
        try {
            listed = nodes.list();
        } catch (ApiException e) {
            return Optional.of("its API server cannot be reached or refuses us: " + describe(e));
        } catch (RuntimeException e) {
            return Optional.of("its API server cannot be reached: " + e.getMessage());
        }
        if (listed.isEmpty()) {
            return Optional.of("it has no nodes");
        }
        if (listed.stream().noneMatch(node -> isReady(node) && !isCordoned(node))) {
            if (listed.stream().allMatch(node -> isReady(node) && isCordoned(node))) {
                return Optional.of("every node of the cluster is cordoned (SchedulingDisabled), so no new pod can start, eg the pods that a Helm "
                    + "uninstall runs as hooks.  Uncordon them with 'kubectl uncordon <node>': "
                    + String.join(", ", listed.stream().map(n -> n.getMetadata().getName()).toList()));
            }
            return Optional.of("none of the " + listed.size() + " node(s) of the cluster is Ready and schedulable, so no new pod can start: "
                + String.join(", ", listed.stream().map(ClusterHealth::describe).toList()));
        }
        return Optional.empty();
    }

    private static boolean isCordoned(V1Node node) {
        return node.getSpec() != null && Boolean.TRUE.equals(node.getSpec().getUnschedulable());
    }

    private static String describe(V1Node node) {
        return node.getMetadata().getName() + (isReady(node) ? "" : " (NotReady)") + (isCordoned(node) ? " (SchedulingDisabled)" : "");
    }

    private static boolean isReady(V1Node node) {
        if (node.getStatus() == null || node.getStatus().getConditions() == null) {
            return false;
        }
        for (V1NodeCondition condition : node.getStatus().getConditions()) {
            if ("Ready".equals(condition.getType())) {
                return "True".equals(condition.getStatus());
            }
        }
        return false;
    }

    private static String describe(ApiException e) {
        return e.getCode() == 0 ? String.valueOf(e.getMessage()) : "HTTP " + e.getCode() + " " + e.getMessage();
    }
}
