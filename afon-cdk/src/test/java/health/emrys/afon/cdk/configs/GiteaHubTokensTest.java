package health.emrys.afon.cdk.configs;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The hub's {@code afon_git.py}, run with Python as the hub runs it, so that what takes a redeploy of the hub to find is found here.  Needs {@code python3}: the
 * test is skipped without it.  How Gitea answers its calls is checked against a Gitea in Docker by {@code GiteaHubTokensSpec}, an acceptance spec.
 */
class GiteaHubTokensTest {

    /** Copies the hub's modules and the harness to a dir, and runs the harness there, as a script, so that nothing else is on Python's path. */
    static String run(Path dir, Map<String, String> environment) throws IOException, InterruptedException {
        for (String file : new String[]{"afon_git.py", "afon_desktop.py"}) {
            copy("/jupyterhub/" + file, dir.resolve(file));
        }
        copy("/jupyterhub/afon_git_harness.py", dir.resolve("afon_git_harness.py"));
        ProcessBuilder builder = new ProcessBuilder("python3", "afon_git_harness.py").directory(dir.toFile()).redirectErrorStream(true);
        builder.environment().putAll(environment);
        Process process = builder.start();
        String output;
        try (InputStream in = process.getInputStream()) {
            output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(process.waitFor(5, TimeUnit.MINUTES)).as(output).isTrue();
        assertThat(process.exitValue()).as(output).isZero();
        return output;
    }

    static boolean has(String... command) {
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            return process.waitFor(1, TimeUnit.MINUTES) && process.exitValue() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    private static void copy(String resource, Path target) throws IOException {
        try (InputStream in = GiteaHubTokensTest.class.getResourceAsStream(resource)) {
            Files.write(target, in.readAllBytes());
        }
    }

    /** KubeSpawner puts every value of a pod's environment through str.format, so a brace in one, eg in a shell function, failed every spawn. */
    @Test
    void givesAPodAnEnvironmentThatKubeSpawnerCanExpand(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(has("python3", "--version"), "no python3");

        assertThat(run(dir, Map.of("AFON_GITEA_URL", "http://gitea-http:3000")))
            .contains("OK the environment of a pod survives the formatting of KubeSpawner");
    }
}
