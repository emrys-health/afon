package health.emrys.afon.ops.smoke;

import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.FilePropertyProvider;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The hosts that an ingress may serve.
 */
class NetworkSmokeIngressHostsTest {

    private final AfonPropertyProvider properties = new FilePropertyProvider("../templates/config");

    @Test
    void allowsTheGitSubdomainInAProjectStackOnly() {
        properties.setValue(AfonProperty.AWS_JUPYTER_DOMAIN_NAME, "jupyter.example.org");
        assertThat(NetworkSmokeMain.allowedIngressHosts(properties)).contains("jupyter.example.org", "auth.jupyter.example.org")
                                                                    .doesNotContain("git.jupyter.example.org");

        properties.setValue(AfonProperty.PROJECT_ID, "xyz-yyyy-nnnn");
        assertThat(NetworkSmokeMain.allowedIngressHosts(properties)).contains("git.jupyter.example.org");
    }
}
