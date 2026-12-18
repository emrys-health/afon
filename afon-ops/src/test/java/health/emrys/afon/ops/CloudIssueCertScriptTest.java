package health.emrys.afon.ops;

import health.emrys.afon.config.AfonCloud;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which domains {@code scripts/<cloud>/issue-cert.sh --check} looks at, run by bash with a CLI of the cloud that says that each has a cert, so that
 * nothing is asked of the cloud.  What the stack serves is given as the launcher would give it.
 */
class CloudIssueCertScriptTest {

    private static final Path ROOT = Path.of("..").toAbsolutePath().normalize();
    private static final String[] ALL_DOMAINS = {"oidc.test", "jupyter.test", "auth.jupyter.test", "polaris.test"};

    @TempDir
    Path dir;

    private void stubCliAndConfig(AfonCloud cloud) throws IOException {
        String name = name(cloud);
        String prefix = name.toUpperCase(Locale.ROOT);
        Path bin = Files.createDirectories(dir.resolve("bin"));
        // aws answers a query for a cert with its ARN, while az and gcloud only have to succeed
        for (String cli : List.of("aws", "az", "gcloud")) {
            Path stub = Files.writeString(bin.resolve(cli), "#!/usr/bin/env bash\necho arn:aws:acm:eu-west-2:000000000000:certificate/stub\n");
            stub.toFile().setExecutable(true);
        }
        Path config = Files.createDirectories(dir.resolve("afon-home/config"));
        Files.writeString(config.resolve("afon.properties"), "OIDC_DOMAIN_NAME=oidc.test\n");
        Files.writeString(config.resolve("afon-" + name + ".properties"),
                          prefix + "_JUPYTER_DOMAIN_NAME=jupyter.test\n" + prefix + "_POLARIS_DOMAIN_NAME=polaris.test\n"
                          + "AZURE_KEY_VAULT_NAME=vault\nGCP_PROJECT_ID=project\nGCP_SECRETS_ENABLED=true\n");
        for (String file : List.of("catalogs.properties", "catalogs-" + name + ".properties", "secret.properties", "secret-" + name + ".properties")) {
            Files.writeString(config.resolve(file), "");
        }
    }

    private static String name(AfonCloud cloud) {
        return cloud.name().toLowerCase(Locale.ROOT);
    }

    /** The stack that the launcher says that the script is given serves Polaris only. */
    private static String polarisStack(AfonCloud cloud) {
        return name(cloud) + "-polaris";
    }

    private String check(AfonCloud cloud, Map<String, String> env, String... args) throws IOException, InterruptedException {
        stubCliAndConfig(cloud);
        List<String> command = new ArrayList<>(List.of("bash", ROOT + "/scripts/" + name(cloud) + "/issue-cert.sh", "--check"));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().keySet().removeIf(variable -> variable.startsWith("AFON_") || variable.equals("PROJECT_ID"));
        builder.environment().put("PATH", dir.resolve("bin") + ":" + System.getenv("PATH"));
        builder.environment().put("AFON_ROOT", ROOT.toString());
        builder.environment().put("AFON_HOME", dir.resolve("afon-home").toString());
        builder.environment().put("AFON_STACK_ID", polarisStack(cloud));
        builder.environment().put("AFON_STACK_DOMAINS", cloud.name() + "_POLARIS_DOMAIN_NAME");
        builder.environment().putAll(env);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as(output).isZero();
        return output;
    }

    @ParameterizedTest
    @EnumSource(AfonCloud.class)
    void takesTheStackFromAfonStackAsTheLauncherHandsItOn(AfonCloud cloud) throws Exception {
        assertThat(check(cloud, Map.of("AFON_STACK", polarisStack(cloud))))
            .contains("Using the domains of the stack " + polarisStack(cloud), "polaris.test").doesNotContain("jupyter.test", "oidc.test");
    }

    @ParameterizedTest
    @EnumSource(AfonCloud.class)
    void checksEveryDomainWithoutAStack(AfonCloud cloud) throws Exception {
        assertThat(check(cloud, Map.of())).contains(ALL_DOMAINS).doesNotContain("Using the domains");
    }

    @ParameterizedTest
    @EnumSource(AfonCloud.class)
    void takesTheStackGivenOverAfonStack(AfonCloud cloud) throws Exception {
        assertThat(check(cloud, Map.of("AFON_STACK", name(cloud) + "-full"), "--stack", polarisStack(cloud)))
            .contains("Using the domains of the stack " + polarisStack(cloud), "polaris.test").doesNotContain("jupyter.test", "oidc.test");
    }

    /** Only a project stack, one with a PROJECT_ID, with GITEA_ACCESS oidc serves Git, whatever the cloud calls its own project. */
    @ParameterizedTest
    @EnumSource(AfonCloud.class)
    void looksForTheGitCertOnlyWhereGitIsServed(AfonCloud cloud) throws Exception {
        Map<String, String> env = Map.of("AFON_STACK", name(cloud) + "-full",
                                         "AFON_STACK_ID", name(cloud) + "-full",
                                         "AFON_STACK_DOMAINS", cloud.name() + "_JUPYTER_DOMAIN_NAME");
        assertThat(check(cloud, env)).contains("auth.jupyter.test").doesNotContain("git.jupyter.test");

        Map<String, String> project = new HashMap<>(env);
        project.put("PROJECT_ID", "project1");
        assertThat(check(cloud, project)).doesNotContain("git.jupyter.test");

        project.put("GITEA_ACCESS", "oidc");
        assertThat(check(cloud, project)).contains("git.jupyter.test");
    }

    /** Only AWS takes the name of a certificate. */
    @Test
    void takesTheCertificateNamedOverAfonStack() throws Exception {
        Map<String, String> env = Map.of("AFON_STACK", polarisStack(AfonCloud.AWS));
        assertThat(check(AfonCloud.AWS, env, "jupyter")).contains("jupyter.test").doesNotContain("polaris.test", "Using the domains");
        assertThat(check(AfonCloud.AWS, env, "all")).contains(ALL_DOMAINS).doesNotContain("Using the domains");
    }

    /** On Azure and GCP the arg is the issuer, which names no certificate. */
    @ParameterizedTest
    @EnumSource(value = AfonCloud.class, names = {"AZURE", "GCP"})
    void takesTheStackFromAfonStackThoughAnIssuerIsGiven(AfonCloud cloud) throws Exception {
        assertThat(check(cloud, Map.of("AFON_STACK", polarisStack(cloud)), "acme"))
            .contains("Using the domains of the stack " + polarisStack(cloud), "polaris.test").doesNotContain("jupyter.test", "oidc.test");
    }
}
