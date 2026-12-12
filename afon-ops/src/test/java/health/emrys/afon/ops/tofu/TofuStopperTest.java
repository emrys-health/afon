package health.emrys.afon.ops.tofu;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Tofu is interrupted, and given time to save its state, when the run is stopped. */
class TofuStopperTest {

    /** @return a process that has set up what it does on SIGINT, which it says by printing a line */
    private static Process process(String onInterrupt) throws IOException {
        Process process = new ProcessBuilder("perl", "-e", "$| = 1; $SIG{INT} = " + onInterrupt + "; print qq(ready\\n); sleep 60").start();
        new BufferedReader(new InputStreamReader(process.getInputStream())).readLine();
        return process;
    }

    @Test
    void interruptsAndWaitsForTheProcessToExit() throws Exception {
        Process process = process("sub { exit 3 }");

        TofuStopper.stop(process.toHandle(), Duration.ofSeconds(30), true);

        assertThat(process.waitFor(5, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).isEqualTo(3);
    }

    @Test
    void doesNotInterruptAProcessAlreadyInterrupted() throws Exception {
        Process process = process("sub { exit 3 }");
        // it exits on its own, as tofu does after the Ctrl-C that it had with the JVM: a SIGINT now would make it exit with 3
        new ProcessBuilder("kill", "-TERM", Long.toString(process.pid())).start().waitFor();

        TofuStopper.stop(process.toHandle(), Duration.ofSeconds(30), false);

        assertThat(process.waitFor(5, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).isNotEqualTo(3);
    }

    @Test
    void warnsNamingTheResourcesNotInTheStateAndHowToDeleteThem() {
        assertThat(TofuStopper.unrecordedWarning("azure-keycloak", List.of("azurerm_kubernetes_cluster.aks (full-cluster)")))
            .contains("\n- azurerm_kubernetes_cluster.aks (full-cluster)\n")
            .contains("afon-cli.sh manage-stack delete azure-keycloak")
            .contains("afon-cli.sh azure-cluster-cleanup azure-keycloak --force");
    }

    @Test
    void saysThatTheStoppedStackMustBeDeleted() {
        assertThat(TofuStopper.stoppedMessage("gcp-keycloak", "The cluster c is in the tofu state.", false))
            .contains("no further steps will run.\nThe cluster c is in the tofu state.\n")
            .contains("The stack must be deleted, with: afon-cli.sh manage-stack delete gcp-keycloak");
    }

    @Test
    void killsAProcessThatDoesNotExitInTime() throws Exception {
        Process process = process("'IGNORE'");

        TofuStopper.stop(process.toHandle(), Duration.ofSeconds(1), true);

        assertThat(process.waitFor(5, TimeUnit.SECONDS)).isTrue();
    }
}
