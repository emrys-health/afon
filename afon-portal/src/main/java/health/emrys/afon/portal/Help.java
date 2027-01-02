package health.emrys.afon.portal;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

/**
 * The help that the launcher prints.  This is the one thing that the portal runs, so it runs only for the commands that have help, with {@code -h} and
 * nothing else, and without a shell.  The launcher that is run may be older than the portal, and one that does not know that {@code -h} asks for help runs
 * the command.
 */
@Component
class Help {

    /**
     * The commands that the cli has help for: those with docs in the {@code help} resources of afon-ops, and those that its {@code AfonCliApplication} says
     * print their own.  A command that the cli gains help for is to be added here: a test checks only that the cli has help for each of these.
     */
    static final SortedSet<String> COMMANDS = Collections.unmodifiableSortedSet(new TreeSet<>(List.of(
        "aws-ses-identity", "azure-identity-admin", "azure-login-oidc", "azure-roles", "cdktf-store", "check-oidc", "config-secrets", "config-validate",
        "config-vault",
        "configure-users", "data-synthetic-ehr", "db-whitelist", "docker-image", "generate-py-spark-context", "generate-py-spark-keycloak", "gitea-status",
        "github-cloud-env", "github-cloud-identity", "github-cloud-resources", "github-env-setup", "github-milestones", "github-secrets", "github-workflow",
        "guacamole-db-smoke", "kube-exec", "logs-store", "manage-data", "manage-identity", "manage-polaris-catalogs", "manage-project-stack", "manage-stack",
        "network-smoke", "project-pods", "project-secret", "project-smtp", "project-store", "purge-redirect-uris", "register-polaris-table", "show-env",
        "signing-enforce-check", "signing-public-key", "signing-registry", "signing-report", "smoke-notebook", "smoke-signing", "smoke-test",
        "spark-connect-gcs-read-smoke", "spark-connect-s3-read-smoke", "spark-connect-smoke", "spark-polaris-smoke", "tofu-key",
        "tofu-variables", "validate-stack")));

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
     * @param command one of {@link #COMMANDS}, or blank for the help of the launcher itself
     * @throws IllegalArgumentException for any other
     */
    Output of(String command) {
        if (!command.isBlank() && !COMMANDS.contains(command)) {
            throw new IllegalArgumentException("There is no help for " + command);
        }
        List<String> arguments = command.isBlank() ? List.of("-h") : List.of(command, "-h");
        List<String> run = new ArrayList<>(List.of(settings.cli().toString(), "--home", settings.home().toString()));
        run.addAll(arguments);
        String typed = settings.cli().getFileName() + " " + String.join(" ", arguments);
        if (!Files.isExecutable(settings.cli())) {
            return new Output(typed, "There is no " + settings.cli() + " to run.");
        }
        return new Output(typed, run(run));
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
