package health.emrys.afon.cdk.configs;

import health.emrys.afon.cdk.DockerImageResolver;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.FilePropertyProvider;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SparkWorkloadsTest {

    private static final SparkWorkloads.ClientTokens TOKENS =
        new SparkWorkloads.ClientTokens("xyz-2026-0001-tre", "mfa", "xyz-2026-0001-tre", "xyz-2026-0001");

    @Test
    void sparkConnectServerRegistersNoCatalogsOrCredentials() {
        String command = new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "https://oidc.example/realms/polaris", TOKENS).startConnectCommand();

        assertThat(command)
            .contains("org.apache.iceberg.spark.extensions.IcebergSparkSessionExtensions")
            .doesNotContain("spark.sql.catalog.")
            .doesNotContain(".credential")
            .doesNotContain(".token");
    }

    @Test
    void sparkConnectWaitsForTheMasterToBeReadyAndFailsIfItIsNot() {
        String command = new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "https://oidc.example/realms/polaris", TOKENS).waitForMasterCommand();

        assertThat(command)
            .contains("kubectl get pod emrys-master-0")
            .contains("kubectl wait --for=condition=Ready pod/emrys-master-0 --timeout=600s")
            .contains("exit 1")
            // a shell expansion would be read by Terraform as an interpolation
            .doesNotContain("${");
    }

    @Test
    void sparkConnectLetsInOnlyClientsWithATokenOfTheRealmAndRefusesJvmCode() {
        String command = new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "https://oidc.example/realms/polaris", TOKENS)
            .startConnectCommand();

        assertThat(command)
            .contains("\"spark.connect.grpc.interceptor.classes\":\"health.emrys.afon.spark.guard.SparkConnectGuardInterceptor\"")
            .contains("\"spark.sql.extensions\":\"org.apache.iceberg.spark.extensions.IcebergSparkSessionExtensions,"
                      + "health.emrys.afon.spark.guard.SparkGuardExtensions\"")
            .contains("\"spark.afon.connect.issuer\":\"https://oidc.example/realms/polaris\"")
            .contains("\"spark.afon.connect.keysUrl\":\"https://oidc.example/realms/polaris/protocol/openid-connect/certs\"");
    }

    @Test
    void sparkConnectLetsInOnlyTheTokensOfTheProjectStacksTre() {
        String command = new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "https://oidc.example/realms/polaris", TOKENS)
            .startConnectCommand();

        assertThat(command)
            .contains("\"spark.afon.connect.audience\":\"xyz-2026-0001-tre\"")
            .contains("\"spark.afon.connect.acr\":\"mfa\"")
            .contains("\"spark.afon.connect.azp\":\"xyz-2026-0001-tre\"")
            .contains("\"spark.afon.connect.project\":\"xyz-2026-0001\"");
    }

    @Test
    void theTokensAreThoseOfTheProjectStacksTreClient() {
        AfonPropertyProvider properties = new FilePropertyProvider("../templates/config");
        properties.setValue(AfonProperty.OIDC_AUDIENCE, "xyz-2026-0001-tre");
        properties.setValue(AfonProperty.OIDC_ACR, "mfa");
        properties.setValue(AfonProperty.PROJECT_ID, "xyz-2026-0001");

        assertThat(SparkWorkloads.ClientTokens.of(properties)).isEqualTo(TOKENS);
    }

    @Test
    void sparkConnectIsNotDeployedOutsideAProjectStack() {
        // the template has the keys of a project stack, empty
        AfonPropertyProvider noProject = new FilePropertyProvider("../templates/config");

        assertThatThrownBy(() -> SparkWorkloads.ClientTokens.of(noProject))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("OIDC_AUDIENCE");
    }

    @Test
    void everyRequirementOfTheTokensMustBeGiven() {
        assertThatThrownBy(() -> new SparkWorkloads.ClientTokens("xyz-2026-0001-tre", "mfa", "xyz-2026-0001-tre", " "))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theDriverHasNoTokenOfItsServiceAccountForUsersToRead() {
        String command = new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "https://oidc.example/realms/polaris", TOKENS)
            .startConnectCommand();

        assertThat(command).contains("\"automountServiceAccountToken\":false");
    }

    @Test
    void theRealmMustBeAnHttpsUrl() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "http://oidc.example/realms/polaris", TOKENS))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
