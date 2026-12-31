package health.emrys.afon.cdk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import health.emrys.afon.config.StackId;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The plans of the stacks of KeyCloak and of Polaris alone, which are monitored as the full ones are: their metrics are scraped, and
 * their logs are kept in the bucket of {@code <CLOUD>_LOKI_BUCKET}.
 */
class MonitoredStacksTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode releases(String stack, Path dir, Map<String, String> overrides) throws Exception {
        Map<String, String> config = new HashMap<>(overrides);
        // which Loki needs on GCP
        config.put("GOOGLE_APPLICATION_CREDENTIALS", "{\"type\":\"service_account\"}");
        return JSON.readTree(SynthesisSupport.synthesise(StackId.parse(stack), dir, config)).path("resource").path("helm_release");
    }

    @ParameterizedTest
    @CsvSource({
        "aws-keycloak, keycloak, polaris", "azure-keycloak, keycloak, polaris", "gcp-keycloak, keycloak, polaris",
        "aws-polaris, polaris, keycloak", "azure-polaris, polaris, keycloak", "gcp-polaris, polaris, keycloak"
    })
    void theMetricsOfWhatTheStackDeploysAreScraped(String stack, String deployed, String absent, @TempDir Path dir) throws Exception {
        JsonNode releases = releases(stack, dir, Map.of());

        assertThat(releases.path("prometheusRelease").path("values").toString())
            .contains("app: " + deployed)
            .doesNotContain("app: " + absent);
        assertThat(releases.has("lokiRelease")).isTrue();
        assertThat(releases.has("promtailRelease")).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"aws-keycloak", "azure-keycloak", "gcp-keycloak", "aws-polaris", "azure-polaris", "gcp-polaris"})
    void theLogsAreKeptInABucketOfTheirOwn(String stack, @TempDir Path dir) throws Exception {
        String cloud = stack.substring(0, stack.indexOf('-'));

        String type = stack.substring(stack.indexOf('-') + 1);

        assertThat(releases(stack, dir, Map.of()).path("lokiRelease").path("values").toString())
            .contains("golden-" + cloud + "-loki-bucket")
            .containsPattern("path_prefix: " + type + "-[^/]+/index/");
    }

    @ParameterizedTest
    @ValueSource(strings = {"aws-polaris", "azure-polaris", "gcp-polaris"})
    void theMonitoringNeedsItsBucket(String stack, @TempDir Path dir) {
        String property = stack.substring(0, stack.indexOf('-')).toUpperCase(Locale.ROOT) + "_LOKI_BUCKET";

        assertThatThrownBy(() -> releases(stack, dir, Map.of(property, " ")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageStartingWith(property + " is not set");
    }
}
