package health.emrys.afon.ops.smoke;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import health.emrys.afon.cdk.StackComponent;
import health.emrys.afon.cdk.StackDefinitions;
import health.emrys.afon.cdk.components.KeycloakComponent;
import health.emrys.afon.cdk.components.MonitoringComponent;
import health.emrys.afon.cdk.components.PolarisComponent;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.ConfigUtils;
import health.emrys.afon.config.StackId;
import health.emrys.afon.ops.kube.KubeClient;
import health.emrys.afon.ops.kube.tools.LokiClient;
import health.emrys.afon.ops.kube.tools.PortForwarder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Callable;

import static health.emrys.afon.config.AfonProperty.CLUSTER_NAME;
import static health.emrys.afon.ops.smoke.config.SmokeConfig.smokeTestProperties;
import static java.lang.String.format;

/**
 * Checks, through port-forwards, that the monitoring of a stack is up: Prometheus scrapes the pods of the stack and knows its
 * Alertmanager, Loki has the logs of those pods, and Grafana reaches Loki.  All the checks are run, and the failed ones are
 * reported together.
 * <p>
 * Usage: {@code monitoring-smoke <stack-id>}, eg {@code monitoring-smoke aws-keycloak}.  It acts on the cluster of the stack's
 * own kube config, whatever the current kubectl context.
 */
public class MonitoringSmokeMain {

    private static final Logger logger = LoggerFactory.getLogger(MonitoringSmokeMain.class);

    private static final ObjectMapper JSON = new ObjectMapper();

    /** How many times a check is tried, as what was just deployed may not have been scraped or shipped yet. */
    private static final int      RETRIES  = 6;
    /** How far back the logs are read at most, within what Loki allows a query to span. */
    private static final Duration LOOKBACK = Duration.ofDays(29);

    private final AfonPropertyProvider properties;
    private final StackId              stackId;
    private final List<String>         failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Usage: monitoring-smoke <stack-id>, eg monitoring-smoke aws-keycloak");
        }
        try {
            new MonitoringSmokeMain(smokeTestProperties(), StackId.parse(args[0])).run();
        } catch (Exception e) {
            logger.error(e.getMessage());
            throw e;
        }
    }

    MonitoringSmokeMain(AfonPropertyProvider properties, StackId stackId) {
        this.properties = properties;
        this.stackId    = stackId;
    }

    void run() throws Exception {
        List<String> apps = monitoredApps(stackId, properties);
        Path kubeConfig = Path.of(ConfigUtils.kubeConfigPath(stackId));
        if (!Files.exists(kubeConfig)) {
            throw new IllegalStateException(format("No kube config of %s at %s: write it with %s-update-kube-config %s",
                                                   stackId, kubeConfig, stackId.cloud().toString().toLowerCase(), stackId));
        }
        try (KubeClient client = new KubeClient(properties, kubeConfig.toString())) {
            List<String> pods = new ArrayList<>();
            for (String app : apps) {
                pods.add(runningPod(client, "app=" + app));
            }
            checkPrometheus(client, pods);
            checkAlertmanager(client);
            checkLoki(client, pods);
            checkGrafana(client);
        }
        if (!failures.isEmpty()) {
            throw new IllegalStateException(format("The monitoring of %s is not fully up:%n- %s",
                                                   stackId, String.join(System.lineSeparator() + "- ", failures)));
        }
        logger.info("The monitoring of {} is up", stackId);
    }

    /**
     * @return the {@code app} labels of the pods that the monitoring of the stack is to watch, ie those of its components
     * @throws IllegalStateException if the stack has no monitoring
     */
    static List<String> monitoredApps(StackId stackId, AfonPropertyProvider properties) {
        List<StackComponent> components = StackDefinitions.get(stackId).componentsFor(properties);
        if (components.stream().noneMatch(MonitoringComponent.class::isInstance)) {
            throw new IllegalStateException(format("The stack %s has no monitoring", stackId));
        }
        List<String> apps = new ArrayList<>();
        if (components.stream().anyMatch(KeycloakComponent.class::isInstance)) {
            apps.add("keycloak");
        }
        if (components.stream().anyMatch(PolarisComponent.class::isInstance)) {
            apps.add("polaris");
        }
        return apps;
    }

    private void checkPrometheus(KubeClient client, List<String> pods) {
        check("Prometheus", () -> {
            try (PortForwarder forward = forward(client, "app.kubernetes.io/name=prometheus", 9090)) {
                String url = url(forward);
                check("Prometheus has an Alertmanager", () -> retried(() -> requireAlertmanager(url)));
                for (String pod : pods) {
                    check("Prometheus scrapes " + pod, () -> retried(() -> requireScraped(url, pod)));
                }
            }
            return null;
        });
    }

    private void checkAlertmanager(KubeClient client) {
        check("Alertmanager", () -> {
            try (PortForwarder forward = forward(client, "app.kubernetes.io/name=alertmanager", 9093)) {
                return retried(() -> get(url(forward) + "/-/ready", null));
            }
        });
    }

    private void checkLoki(KubeClient client, List<String> pods) {
        check("Loki", () -> {
            // the tenant is the name of the cluster of the stack, which Promtail pushes the logs as
            String tenant = stackId.type() + "-" + properties.getValue(CLUSTER_NAME);
            try (LokiClient loki = new LokiClient(client, tenant)) {
                for (String pod : pods) {
                    OffsetDateTime earliest = OffsetDateTime.now().minus(LOOKBACK);
                    OffsetDateTime started = LokiClient.startTimeOf(client, pod);
                    OffsetDateTime start = started.isAfter(earliest) ? started : earliest;
                    check("Loki has the logs of " + pod, () -> retried(() -> {
                        if (loki.queryRange(format("{namespace=\"default\", pod=\"%s\"}", pod), start, 1).isEmpty()) {
                            throw new IllegalStateException(format("no logs of %s in the tenant %s", pod, tenant));
                        }
                        return null;
                    }));
                }
            }
            return null;
        });
    }

    private void checkGrafana(KubeClient client) {
        check("Grafana reaches Loki", () -> {
            String password = new String(client.secretValue(MonitoringComponent.MONITORING_NAMESPACE,
                                                            "kube-prometheus-stack-grafana", "admin-password"),
                                         StandardCharsets.UTF_8);
            try (PortForwarder forward = forward(client, "app.kubernetes.io/name=grafana", 3000)) {
                String url = url(forward);
                return retried(() -> requireGrafanaReachesLoki(url, password));
            }
        });
    }

    /**
     * @param url that of Prometheus
     */
    static Void requireScraped(String url, String pod) throws Exception {
        String query = URLEncoder.encode(format("up{pod=\"%s\"}", pod), StandardCharsets.UTF_8);
        JsonNode result = JSON.readTree(get(url + "/api/v1/query?query=" + query, null)).path("data").path("result");
        if (result.isEmpty()) {
            throw new IllegalStateException(format("Prometheus has no target for the pod %s", pod));
        }
        for (JsonNode target : result) {
            if (!"1".equals(target.path("value").path(1).asText())) {
                throw new IllegalStateException(format("Prometheus cannot scrape the pod %s", pod));
            }
        }
        return null;
    }

    /**
     * @param url that of Prometheus
     */
    static Void requireAlertmanager(String url) throws Exception {
        JsonNode data = JSON.readTree(get(url + "/api/v1/alertmanagers", null)).path("data");
        if (data.path("activeAlertmanagers").isEmpty()) {
            throw new IllegalStateException("Prometheus has no active Alertmanager to send its alerts to");
        }
        return null;
    }

    /**
     * Asks Loki for its labels through the data source of Grafana, as a user's queries go.
     *
     * @param url that of Grafana
     */
    static Void requireGrafanaReachesLoki(String url, String password) throws Exception {
        String authorization = "Basic " + Base64.getEncoder().encodeToString(("admin:" + password).getBytes(StandardCharsets.UTF_8));
        String uid = JSON.readTree(get(url + "/api/datasources/name/Loki", authorization)).path("uid").asText();
        JsonNode labels = JSON.readTree(get(url + "/api/datasources/proxy/uid/" + uid + "/loki/api/v1/labels", authorization));
        if (!"success".equals(labels.path("status").asText()) || labels.path("data").isEmpty()) {
            throw new IllegalStateException("Grafana got no labels from its Loki data source: " + labels);
        }
        return null;
    }

    /**
     * @return the body of the response
     * @throws IllegalStateException if its status is not 200
     */
    static String get(String url, String authorization) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException(format("%s answered %d", url, response.statusCode()));
            }
            return response.body();
        }
    }

    private void check(String what, Callable<?> check) {
        try {
            check.call();
            logger.info("Checked: {}", what);
        } catch (Exception e) {
            logger.error("Failed: {}: {}", what, e.getMessage());
            failures.add(what + ": " + e.getMessage());
        }
    }

    private static <T> T retried(Callable<T> check) throws Exception {
        return LokiClient.withRetries(RETRIES, check);
    }

    private static PortForwarder forward(KubeClient client, String label, int port) throws Exception {
        return new PortForwarder(client, MonitoringComponent.MONITORING_NAMESPACE, runningPod(client, label), 0, port);
    }

    private static String runningPod(KubeClient client, String label) throws Exception {
        return client.runningPodWithLabel(label).orElseThrow(() -> new IllegalStateException(
            "No running pod with the label " + label));
    }

    private static String url(PortForwarder forward) {
        return "http://localhost:" + forward.localPort();
    }
}
