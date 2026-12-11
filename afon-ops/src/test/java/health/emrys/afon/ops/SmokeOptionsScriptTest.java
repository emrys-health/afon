package health.emrys.afon.ops;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The smoke scripts take long options only, as {@code afon-cli.sh} takes some short ones for its own.
 */
class SmokeOptionsScriptTest {

    private static final Path SCRIPTS = Path.of("../scripts/smoke").toAbsolutePath().normalize();

    @TempDir
    Path home;

    private record Result(int status, String output) {
    }

    private Result run(String script, String arg) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder("bash", SCRIPTS.resolve(script).toString(), arg).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("AFON_"));
        builder.environment().put("AFON_HOME", home.toString());
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Result(process.waitFor(), output);
    }

    @ParameterizedTest
    @CsvSource({"test.sh,-e", "test.sh,-s", "test.sh,-t", "test.sh,-l", "test.sh,-lc", "test.sh,-lf", "test.sh,-p",
                "notebook.sh,-e", "notebook.sh,-n", "notebook.sh,-l", "signing.sh,-e"})
    void rejectsAShortOption(String script, String option) throws Exception {
        Result result = run(script, option);
        assertThat(result.status()).as(result.output()).isNotZero();
        assertThat(result.output()).contains("Unknown option", option);
    }

    @ParameterizedTest
    @CsvSource({"test.sh", "notebook.sh", "signing.sh"})
    void showsTheUsageWithTheShortFormOfHelpOnly(String script) throws Exception {
        Result result = run(script, "-h");
        assertThat(result.status()).as(result.output()).isZero();
        assertThat(result.output()).contains("--env").doesNotContainPattern("\\|-(e|s|t|l|lc|lf|p|n)\\b");
    }
}
