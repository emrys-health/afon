package health.emrys.afon.cdk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import health.emrys.afon.config.StackId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What needs a database depends on the check that the cluster can reach it, see {@link DatabaseChecker}.
 */
class DatabaseCheckerTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    // which Loki, of the monitoring of the GCP stacks, needs
    private static final Map<String, String> OVERRIDES =
        Map.of("GOOGLE_APPLICATION_CREDENTIALS", "{\"type\":\"service_account\"}");

    // what the fixed values of the synthesis set, and the port of Postgres
    private static final String POLARIS_CHECK   = DatabaseChecker.name("golden-polaris-db-host", 5432);
    private static final String GUACAMOLE_CHECK = DatabaseChecker.name("golden-guacamole-db-host", 5432);

    private static JsonNode resources(String stack, Path dir) throws Exception {
        return JSON.readTree(SynthesisSupport.synthesise(StackId.parse(stack), dir, OVERRIDES)).path("resource");
    }

    private static JsonNode jobs(JsonNode resources) {
        return resources.path("kubernetes_job_v1");
    }

    private static String dependsOn(JsonNode resources, String type, String id) {
        // a resource of a construct of its own has an id made of its path and a hash, eg polaris_polarisDbInitJob_1A2B3C4D
        List<JsonNode> found = resources.path(type).properties().stream()
                                        .filter(resource -> resource.getKey().contains(id))
                                        .map(Map.Entry::getValue)
                                        .toList();
        assertThat(found).as("%s %s in the plan", type, id).hasSize(1);
        return found.getFirst().path("depends_on").toString();
    }

    @ParameterizedTest
    @ValueSource(strings = {"aws-full", "azure-full", "gcp-full"})
    void eachDatabaseOfTheFullStacksIsCheckedOnce(String stack, @TempDir Path dir) throws Exception {
        JsonNode jobs = jobs(resources(stack, dir));

        // Polaris, KeyCloak and Gitea share one host, Guacamole has another
        assertThat(jobs.properties().stream().map(Map.Entry::getKey).filter(name -> name.startsWith(DatabaseChecker.NAME_PREFIX)))
            .containsExactlyInAnyOrder(POLARIS_CHECK, GUACAMOLE_CHECK);
    }

    @ParameterizedTest
    @ValueSource(strings = {"aws-full", "azure-full", "gcp-full"})
    void whatNeedsADatabaseDependsOnItsCheck(String stack, @TempDir Path dir) throws Exception {
        JsonNode resources = resources(stack, dir);

        String polaris = "kubernetes_job_v1." + POLARIS_CHECK;
        assertThat(dependsOn(resources, "kubernetes_job_v1", "polarisDbInitJob")).contains(polaris);
        assertThat(dependsOn(resources, "helm_release", "gitea")).contains(polaris);
        assertThat(dependsOn(resources, "kubernetes_job_v1", "guacamoleDbInitJob"))
            .contains("kubernetes_job_v1." + GUACAMOLE_CHECK);
        assertThat(resources.path("kubernetes_deployment").properties().stream()
                            .map(deployment -> deployment.getValue().path("depends_on").toString())
                            .filter(dependencies -> dependencies.contains(polaris)))
            .as("the KeyCloak deployment").isNotEmpty();
    }

    @Test
    void theCheckTriesOnceAndIsToldWhatItChecks(@TempDir Path dir) throws Exception {
        JsonNode spec = jobs(resources("gcp-polaris", dir)).path(POLARIS_CHECK).path("spec");

        assertThat(spec.path("backoff_limit").asInt()).isZero();
        String container = spec.path("template").path("spec").path("container").toString();
        assertThat(container).contains("pg_isready", "golden-polaris-db-host", DatabaseChecker.EGRESS_IP_ENV);
        // which tofu would interpolate
        assertThat(container).doesNotContain("${PG");
    }
}
