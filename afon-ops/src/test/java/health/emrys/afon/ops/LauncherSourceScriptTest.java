package health.emrys.afon.ops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code scripts/stack/launcher-source.sh}, run by bash with launchers that only say how they are run.
 */
class LauncherSourceScriptTest {

    private static final Path SCRIPT = Path.of("../scripts/stack/launcher-source.sh").toAbsolutePath().normalize();

    @TempDir
    Path dir;

    private void launcher(Path launcher) throws IOException {
        Files.createDirectories(launcher.getParent());
        Files.writeString(launcher, "#!/usr/bin/env bash\necho \"$(basename \"$0\")|$*|${AFON_ENVS:-}\"\n");
        launcher.toFile().setExecutable(true);
    }

    private String run(Map<String, String> env) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder("bash", "-c", "set -euo pipefail; source '" + SCRIPT + "'; afon docker-image --sign aws")
            .redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("AFON_"));
        builder.environment().putAll(env);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertThat(process.waitFor()).as(output).isZero();
        return output;
    }

    @Test
    void runsAfonShOfTheSourceTreeOverAnInstalledCli() throws Exception {
        launcher(dir.resolve("source/afon.sh"));
        launcher(dir.resolve("cli/afon-cli.sh"));
        Map<String, String> env = Map.of("AFON_ROOT", dir.resolve("source").toString(), "AFON_CLI_DIR", dir.resolve("cli").toString(),
                                         "AFON_ENVS", "A=1", "AFON_RUN_ENVS", "B=2");

        assertThat(run(env)).isEqualTo("afon.sh|-a docker-image --exec-envs A=1 B=2 -- --sign aws|A=1");
    }

    @Test
    void runsAfonCliShOfTheDistributionOtherwise() throws Exception {
        launcher(dir.resolve("cli/afon-cli.sh"));
        String cli = dir.resolve("cli").toString();

        assertThat(run(Map.of("AFON_ROOT", cli))).isEqualTo("afon-cli.sh|docker-image --sign aws|");
        assertThat(run(Map.of("AFON_ROOT", cli, "AFON_RUN_ENVS", "B=2"))).isEqualTo("afon-cli.sh|docker-image --sign aws|B=2");
    }
}
