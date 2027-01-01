package health.emrys.afon.ops.checks;

import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.FilePropertyProvider;
import health.emrys.afon.config.StackId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseChecksTest {

    private static final String JOB    = "database-check-0123abcd";
    private static final String FAILED = """
        \u2502 Error: Waiting for job default/database-check-0123abcd to finish:
        \u2502   job: default/database-check-0123abcd is in
        \u2502 failed state
        \u2502   with kubernetes_job_v1.database-check-0123abcd,
        """;

    @TempDir
    Path dir;

    private AfonPropertyProvider properties(String... lines) throws IOException {
        Files.write(dir.resolve("afon.properties"), List.of(lines));
        return new FilePropertyProvider(dir.toString(), List.of("afon"));
    }

    private static String job(String egressIp) {
        return """
            {"spec": {"template": {"spec": {"containers": [{"env": [
              {"name": "PGHOST", "value": "db.example.com"},
              {"name": "PGPORT", "value": "5432"},
              {"name": "EGRESS_IP", "value": "%s"}]}]}}}}
            """.formatted(egressIp);
    }

    private static DatabaseChecks checks(String egressIp, String log) {
        return new DatabaseChecks(command -> {
            if (command.contains("get") && command.contains("job")) {
                return Optional.of(job(egressIp));
            }
            if (command.contains("logs")) {
                return Optional.of(log);
            }
            if (command.contains("current-context")) {
                return Optional.of("gke_project_europe-west2_cluster\n");
            }
            return command.getFirst().equals("gcloud") ? Optional.of("34.1.2.3\n") : Optional.empty();
        });
    }

    private String explain(DatabaseChecks checks, String stack, AfonPropertyProvider properties) {
        return checks.explain(FAILED, StackId.parse(stack), properties, "kube.config");
    }

    @Test
    void namesEachFailedCheckOnce() {
        assertThat(DatabaseChecks.failedChecks(FAILED)).containsExactly(JOB);
    }

    @Test
    void ignoresTheProgressOfAPassedCheck() {
        assertThat(DatabaseChecks.failedChecks("kubernetes_job_v1." + JOB + ": Creating...\n"
                                                      + "Error: something else")).isEmpty();
    }

    @Test
    void saysToAllowAPinnedAddressWithDbWhitelist() throws IOException {
        String message = explain(checks("1.2.3.4", "not reachable after 180s: no response"), "aws-full",
                                 properties("AWS_EGRESS_IP=1.2.3.4", "POLARIS_DB_HOST=db.example.com"));

        assertThat(message).contains("db.example.com:5432", "no response", "egresses from 1.2.3.4", "db-whitelist aws",
                                     "resume from the failed step")
                           .doesNotContain("not pinned");
    }

    @Test
    void saysHowToPinAnUnpinnedAddressThatItLooksUp() throws IOException {
        String message = explain(checks("", "not reachable after 180s: no response"), "gcp-full",
                                 properties("GCP_EGRESS_IP=", "POLARIS_DB_HOST=db.example.com"));

        assertThat(message).contains("egresses from 34.1.2.3", "not pinned", "gcp-egress-ip create gcp-full", "GCP_EGRESS_IP",
                                     "allow it with 'afon-cli.sh db-whitelist gcp'");
    }

    @Test
    void suggestsDbWhitelistForEachDatabaseThatTheConfigNames() throws IOException {
        for (String database : List.of("KEYCLOAK_DB_URL=jdbc:postgresql://db.example.com:5432/keycloak",
                                       "GUACAMOLE_DB_HOST=db.example.com",
                                       "GITEA_DB_HOST=db.example.com")) {
            String message = explain(checks("1.2.3.4", "not reachable after 180s: no response"), "aws-full",
                                     properties("AWS_EGRESS_IP=1.2.3.4", "POLARIS_DB_HOST=other.example.com", database));

            assertThat(message).as(database).contains("db-whitelist aws");
        }
    }

    @Test
    void doesNotSuggestDbWhitelistForADatabaseThatTheConfigDoesNotName() throws IOException {
        String message = explain(checks("1.2.3.4", "not reachable after 180s: no response"), "aws-full",
                                 properties("AWS_EGRESS_IP=", "POLARIS_DB_HOST=other.example.com"));

        assertThat(message).contains("not pinned").doesNotContain("db-whitelist");
    }

    @Test
    void doesNotSayUnreachableForACheckThatFailedOtherwise() throws IOException {
        String message = explain(checks("1.2.3.4", ""), "aws-full", properties("AWS_EGRESS_IP=1.2.3.4"));

        assertThat(message).contains("describe job " + JOB).doesNotContain("cannot reach");
    }

    @Test
    void saysNothingOfAnotherFailure() throws IOException {
        assertThat(checks("", "").explain("Error: quota exceeded", StackId.parse("aws-full"), properties(), "kube.config"))
            .isEmpty();
    }
}
