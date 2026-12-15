package health.emrys.afon.ops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code scripts/project/secret.sh} makes the secret of a client of a project, {@code tre}, {@code git} or {@code polaris}, the Polaris admin client of the
 * project: run here by bash, into a temporary Afon home.
 */
class ProjectSecretScriptTest {

    private static final Path ROOT = Path.of("..").toAbsolutePath().normalize();

    @TempDir
    Path home;

    private record Result(int status, String output) {
    }

    private Result run(String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("bash", ROOT + "/scripts/project/secret.sh"));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")))
                                                            .directory(ROOT.resolve("scripts").toFile());
        builder.environment().put("AFON_HOME", home.toString());
        Process process = builder.start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Result(process.waitFor(), out);
    }

    @Test
    void makesTheSecretOfThePolarisAdminClientAndNamesTheClientThatItIsFor() throws IOException, InterruptedException {
        Result result = run("lon", "polaris");

        assertThat(result.status()).as(result.output()).isZero();
        Path secret = home.resolve("projects/lon/secrets/polaris.secret");
        assertThat(secret).exists();
        assertThat(Files.readString(secret).strip()).matches("[0-9a-f]{64}");
        assertThat(Files.getPosixFilePermissions(secret)).isEqualTo(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        // the client of the secret is <project>-polaris-admin, not <project>-polaris
        assertThat(result.output()).contains("lon-polaris-admin");
    }

    @Test
    void stillMakesTheSecretsOfTheTreAndGitClients() throws IOException, InterruptedException {
        assertThat(run("lon", "tre").status()).isZero();
        assertThat(run("lon", "git").status()).isZero();
        assertThat(home.resolve("projects/lon/secrets/tre.secret")).exists();
        assertThat(home.resolve("projects/lon/secrets/git.secret")).exists();
        assertThat(run("lon", "tre").output()).doesNotContain("lon-polaris");
    }

    @Test
    void refusesTheOldNameAdminAndAnyOtherClient() throws IOException, InterruptedException {
        for (String client : List.of("admin", "root")) {
            Result result = run("lon", client);
            assertThat(result.status()).as(result.output()).isEqualTo(1);
            assertThat(result.output()).contains("tre, git or polaris");
        }
        assertThat(home.resolve("projects/lon/secrets")).doesNotExist();
    }

    @Test
    void keepsTheSecretThatTheIdentityAndTheConfigWereGivenUnlessForced() throws IOException, InterruptedException {
        assertThat(run("lon", "polaris").status()).isZero();
        Path secret = home.resolve("projects/lon/secrets/polaris.secret");
        String first = Files.readString(secret);

        Result again = run("lon", "polaris");
        assertThat(again.status()).isEqualTo(1);
        assertThat(Files.readString(secret)).isEqualTo(first);

        assertThat(run("lon", "polaris", "--force").status()).isZero();
        assertThat(Files.readString(secret)).isNotEqualTo(first);
    }
}
