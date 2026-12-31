package health.emrys.afon.ops.smoke;

import com.sun.net.httpserver.HttpServer;
import health.emrys.afon.config.FilePropertyProvider;
import health.emrys.afon.config.StackId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The checks of {@link MonitoringSmokeMain} against a local server answering as Prometheus and Grafana do, as what they are
 * port-forwarded to is a cluster.
 */
class MonitoringSmokeMainTest {

    private final Map<String, String> answers = new HashMap<>();
    private       HttpServer          server;
    private       String              url;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String answer = answers.get(exchange.getRequestURI().getPath());
            byte[] body = (answer == null ? "" : answer).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(answer == null ? 404 : 200, body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        url = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void prometheusAnswersUp(String... values) {
        StringBuilder result = new StringBuilder();
        for (String value : values) {
            result.append(result.isEmpty() ? "" : ",").append("{\"value\":[1.0,\"").append(value).append("\"]}");
        }
        answers.put("/api/v1/query", "{\"data\":{\"result\":[" + result + "]}}");
    }

    @Test
    void aPodIsScrapedWhenItsTargetsAreUp() throws Exception {
        prometheusAnswersUp("1");
        MonitoringSmokeMain.requireScraped(url, "keycloak-0");

        prometheusAnswersUp("0");
        assertThatThrownBy(() -> MonitoringSmokeMain.requireScraped(url, "keycloak-0")).hasMessageContaining("cannot scrape");

        prometheusAnswersUp();
        assertThatThrownBy(() -> MonitoringSmokeMain.requireScraped(url, "keycloak-0")).hasMessageContaining("no target");
    }

    @Test
    void prometheusNeedsAnActiveAlertmanager() throws Exception {
        answers.put("/api/v1/alertmanagers", "{\"data\":{\"activeAlertmanagers\":[{\"url\":\"http://am\"}]}}");
        MonitoringSmokeMain.requireAlertmanager(url);

        answers.put("/api/v1/alertmanagers", "{\"data\":{\"activeAlertmanagers\":[]}}");
        assertThatThrownBy(() -> MonitoringSmokeMain.requireAlertmanager(url)).hasMessageContaining("Alertmanager");
    }

    @Test
    void grafanaReachesLokiThroughItsDataSource() throws Exception {
        answers.put("/api/datasources/name/Loki", "{\"uid\":\"abc\"}");
        answers.put("/api/datasources/proxy/uid/abc/loki/api/v1/labels", "{\"status\":\"success\",\"data\":[\"pod\"]}");
        MonitoringSmokeMain.requireGrafanaReachesLoki(url, "password");

        // another tenant than that which Promtail pushes as has no labels
        answers.put("/api/datasources/proxy/uid/abc/loki/api/v1/labels", "{\"status\":\"success\"}");
        assertThatThrownBy(() -> MonitoringSmokeMain.requireGrafanaReachesLoki(url, "password")).hasMessageContaining("no labels");
    }

    @Test
    void anythingButSuccessFails() {
        assertThatThrownBy(() -> MonitoringSmokeMain.get(url + "/-/ready", null)).hasMessageContaining("answered 404");
    }

    @Test
    void theMonitoredPodsAreThoseOfTheComponentsOfTheStack() {
        FilePropertyProvider properties = new FilePropertyProvider("../templates/config");

        assertThat(MonitoringSmokeMain.monitoredApps(StackId.parse("aws-keycloak"), properties)).containsExactly("keycloak");
        assertThat(MonitoringSmokeMain.monitoredApps(StackId.parse("aws-polaris"), properties)).containsExactly("polaris");
        assertThat(MonitoringSmokeMain.monitoredApps(StackId.parse("aws-full"), properties)).containsExactly("keycloak", "polaris");
    }
}
