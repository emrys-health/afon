package health.emrys.afon.ops.kube.tools;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** The command that the error of a missing kubeconfig gives to write it. */
class KeyCloakTunnelWriteCommandTest {

    @Test
    void isTheProjectStackRunOfTheCloudCommandForAProjectStacksKubeconfig() {
        assertThat(KeyCloakTunnel.writeCommand(Path.of("/home/henryp/.afon/cdktf-idp/kube/aws-keycloak.config")))
            .isEqualTo("afon-cli.sh manage-project-stack run idp aws-update-kube-config aws-keycloak");
        assertThat(KeyCloakTunnel.writeCommand(Path.of("/h/.afon/cdktf-central-idp/kube/azure-full.config")))
            .isEqualTo("afon-cli.sh manage-project-stack run central-idp azure-update-kube-config azure-full");
    }

    @Test
    void isTheCommandOfTheStackAloneForAnotherPath() {
        assertThat(KeyCloakTunnel.writeCommand(Path.of("/h/.afon/cdktf/kube/gcp-full.config"))).isEqualTo("afon-cli.sh gcp-update-kube-config gcp-full");
        assertThat(KeyCloakTunnel.writeCommand(Path.of("/tmp/identity.config"))).isEqualTo("afon-cli.sh <cloud>-update-kube-config identity");
    }
}
