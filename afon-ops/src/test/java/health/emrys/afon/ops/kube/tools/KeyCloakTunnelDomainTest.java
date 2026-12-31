package health.emrys.afon.ops.kube.tools;

import io.kubernetes.client.openapi.models.V1Container;
import io.kubernetes.client.openapi.models.V1EnvVar;
import io.kubernetes.client.openapi.models.V1Pod;
import io.kubernetes.client.openapi.models.V1PodSpec;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Keycloak of the identity stack is only configured for a stack that uses it, ie whose OIDC domain it serves.
 */
class KeyCloakTunnelDomainTest {

    private static V1Pod keycloak(String hostname) {
        V1Container container = new V1Container().name("keycloak");
        if (hostname != null) {
            container.env(List.of(new V1EnvVar().name("KC_HOSTNAME").value(hostname)));
        }
        return new V1Pod().spec(new V1PodSpec().containers(List.of(container)));
    }

    @Test
    void servesTheDomainOfItsHostname() {
        assertThat(KeyCloakTunnel.serves(keycloak("https://aws-oidc.dev.click"), "aws-oidc.dev.click")).isTrue();
        assertThat(KeyCloakTunnel.serves(keycloak("aws-oidc.dev.click"), "AWS-OIDC.dev.click")).isTrue();
    }

    @Test
    void servesNoOtherDomain() {
        assertThat(KeyCloakTunnel.serves(keycloak("https://aws-oidc.dev.click"), "azure-oidc.dev.click")).isFalse();
        assertThat(KeyCloakTunnel.serves(keycloak(null), "aws-oidc.dev.click")).isFalse();
        assertThat(KeyCloakTunnel.serves(keycloak("https://aws-oidc.dev.click"), "")).isFalse();
    }
}
