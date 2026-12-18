package health.emrys.afon.cdk.configs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import health.emrys.afon.cdk.SynthesisSupport;
import health.emrys.afon.config.StackId;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * No user's desktop is made at deploy time: the hub makes each one when its user first spawns, with a VNC password of their own derived
 * from the key that it is given.
 */
class VncPasswordsTest {

    /** The JUPYTER_VNC_PASSWORD that {@link SynthesisSupport} configures. */
    private static final String MASTER_KEY = "golden-jupyter-vnc-password";

    private static JsonNode resources;

    @BeforeAll
    static void synthesise(@TempDir Path dir) throws Exception {
        resources = new ObjectMapper().readTree(SynthesisSupport.synthesise(StackId.parse("aws-full"), dir)).path("resource");
    }

    @Test
    void deploysNothingOfAnyOneUser() {
        assertThat(resources.path("kubernetes_service").toString()).doesNotContain("guac-vnc-");
        assertThat(resources.path("kubernetes_secret").toString()).doesNotContain("vnc-password-");
        assertThat(resources.path("kubernetes_config_map").path("guacamoleProvisionCm").toString())
            .doesNotContain("INSERT INTO").doesNotContain("@");
    }

    @Test
    void givesTheHubTheModuleThatMakesADesktopAndTheKeyOfThePasswords() {
        assertThat(resources.path("kubernetes_config_map").path("jupyterhubConfigMap").path("data").path("afon_desktop.py").asText())
            .contains("async def provision(");
        assertThat(resources.path("kubernetes_secret").path("jupyterhubSecret").path("data").path("vnc.key").asText()).isEqualTo(MASTER_KEY);
    }

    @Test
    void givesTheHubTheGuacamoleDatabaseLogin() {
        assertThat(resources.path("kubernetes_secret").path("jupyterhubSecret").path("data").path("guacamole.dbPassword").asText())
            .isEqualTo(resources.path("kubernetes_secret").path("guacamoleDbSecret").path("data").path("password").asText());
    }

    /** KubeSpawner puts every value of a pod's environment through str.format, so one with a brace, eg a shell function, fails every spawn. */
    @Test
    void givesTheNotebookAGitCredentialHelperWithNoBraces() throws Exception {
        String module = new String(JupyterHubConfig.class.getResourceAsStream("/jupyterhub/afon_git.py").readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);

        assertThat(module.lines().filter(line -> line.contains("'GIT_CONFIG_VALUE_0'"))).singleElement().satisfies(line ->
            assertThat(line).contains("$GITEA_TOKEN").doesNotContain("{").doesNotContain("}"));
    }
}
