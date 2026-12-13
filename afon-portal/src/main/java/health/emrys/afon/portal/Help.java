package health.emrys.afon.portal;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

/**
 * The help that the launcher prints.  This is the one thing that the portal runs, so what may be asked for is narrow: not every command of the cli takes
 * {@code -h}, and one that does not takes it as an argument and runs, eg {@code db-smoke -h} runs the smoke test.  Only the commands that are known to do
 * nothing but print their help are run, with {@code -h} and nothing else, and without a shell.
 */
@Component
class Help {

    /**
     * The commands whose {@code -h} only prints: those with docs in the {@code help} resources of afon-ops, which the cli prints in place of running them,
     * and those of manage-project-stack and its roles, which print their usage.  A test holds this to what afon-ops has.
     */
    static final Set<String> COMMANDS = new TreeSet<>(List.of(
        "check-oidc", "configure-users", "docker-image", "generate-py-spark-context", "generate-py-spark-keycloak", "guacamole-db-smoke", "kube-exec",
        "manage-data", "manage-identity", "manage-polaris-catalogs", "manage-project-stack", "manage-stack", "network-smoke", "purge-redirect-uris",
        "register-polaris-table", "show-env", "spark-connect-gcs-read-smoke", "spark-connect-s3-read-smoke", "spark-connect-smoke", "spark-polaris-smoke",
        "validate-stack"));

    private static final int TIMEOUT_SECONDS = 60;
    private static final int MAX_CHARS = 200_000;
    /** What the launcher switches the config and cdktf envs with, and traces with: asking for help changes nothing. */
    private static final List<String> UNSET = List.of("AFON_ENV", "AFON_CONFIG_ENV", "AFON_CDKTF_ENV", "AFON_DEBUG", "AFON_LOGGING_FILE");

    /**
     * @param command what was run, as the deployer would type it
     * @param text    what it printed
     */
    record Output(String command, String text) {
    }

    private final PortalSettings settings;

    Help(PortalSettings settings) {
        this.settings = settings;
    }

    /**
     * @param line a command line of the launcher that asks for help, eg {@code afon-cli.sh manage-project-stack -h}
     * @throws IllegalArgumentException if it asks for anything else
     */
    Output of(String line) {
        List<String> arguments = arguments(line);
        List<String> run = new ArrayList<>(List.of(settings.cli().toString(), "--home", settings.home().toString()));
        run.addAll(arguments);
        String command = settings.cli().getFileName() + " " + String.join(" ", arguments);
        if (!Files.isExecutable(settings.cli())) {
            return new Output(command, "There is no " + settings.cli() + " to run.");
        }
        return new Output(command, run(run));
    }

    /**
     * @return the arguments of the launcher: a command that is known, if one is named, and {@code -h}
     */
    private static List<String> arguments(String line) {
        List<String> words = new ArrayList<>(Arrays.asList(line.trim().split("\\s+")));
        if (words.get(0).endsWith("afon-cli.sh")) {
            words.remove(0);
        }
        if (words.isEmpty() || words.size() > 2 || !Set.of("-h", "--help").contains(words.get(words.size() - 1))) {
            throw new IllegalArgumentException("Only help can be shown: afon-cli.sh -h, or afon-cli.sh <command> -h");
        }
        if (words.size() == 1) {
            return List.of("-h");
        }
        if (!COMMANDS.contains(words.get(0))) {
            throw new IllegalArgumentException("Help can be shown here for: " + String.join(", ", COMMANDS)
                                               + ".  Run any other in a terminal, as not every command takes -h.");
        }
        return List.of(words.get(0), "-h");
    }

    private static String run(List<String> command) {
        try {
            // to a file, so that a command that prints more than a pipe holds does not wait to be read
            Path output = Files.createTempFile("afon-help", ".txt");
            try {
                ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile());
                UNSET.forEach(builder.environment()::remove);
                Process process = builder.start();
                process.getOutputStream().close();
                if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    return "No answer within " + TIMEOUT_SECONDS + " seconds.";
                }
                String text = new String(Files.readAllBytes(output), StandardCharsets.UTF_8);
                return text.length() > MAX_CHARS ? text.substring(0, MAX_CHARS) : text;
            } finally {
                Files.deleteIfExists(output);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }
}
