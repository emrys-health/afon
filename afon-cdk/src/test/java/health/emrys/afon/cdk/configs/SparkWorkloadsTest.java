package health.emrys.afon.cdk.configs;

import health.emrys.afon.cdk.DockerImageResolver;
import health.emrys.afon.config.AfonPropertyProvider;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static health.emrys.afon.config.AfonProperty.SPARK_DRIVER_START_TIMEOUT;
import static health.emrys.afon.spark.Constants.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SparkWorkloadsTest {

    @Test
    void sparkConnectServerRegistersNoCatalogsOrCredentials() {
        String command = new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "https://oidc.example/realms/polaris").startConnectCommand();

        assertThat(command)
            .contains("org.apache.iceberg.spark.extensions.IcebergSparkSessionExtensions")
            .doesNotContain("spark.sql.catalog.")
            .doesNotContain(".credential")
            .doesNotContain(".token");
    }

    @Test
    void sparkConnectWaitsForTheMasterToBeReadyAndFailsIfItIsNot() {
        String command = new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "https://oidc.example/realms/polaris").waitForMasterCommand();

        assertThat(command)
            .contains("kubectl get pod emrys-master-0")
            .contains("kubectl wait --for=condition=Ready pod/emrys-master-0 --timeout=600s")
            .contains("exit 1")
            // a shell expansion would be read by Terraform as an interpolation
            .doesNotContain("${");
    }

    @Test
    void sparkConnectLetsInOnlyClientsWithATokenOfTheRealmAndRefusesJvmCode() {
        String command = new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "https://oidc.example/realms/polaris")
            .startConnectCommand();

        assertThat(command)
            .contains("\"spark.connect.grpc.interceptor.classes\":\"health.emrys.afon.spark.guard.SparkConnectGuardInterceptor\"")
            .contains("\"spark.sql.extensions\":\"org.apache.iceberg.spark.extensions.IcebergSparkSessionExtensions,"
                      + "health.emrys.afon.spark.guard.SparkGuardExtensions\"")
            .contains("\"spark.afon.connect.issuer\":\"https://oidc.example/realms/polaris\"")
            .contains("\"spark.afon.connect.keysUrl\":\"https://oidc.example/realms/polaris/protocol/openid-connect/certs\"");
    }

    @Test
    void theDriverHasNoTokenOfItsServiceAccountForUsersToRead() {
        String command = new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "https://oidc.example/realms/polaris")
            .startConnectCommand();

        assertThat(command).contains("\"automountServiceAccountToken\":false");
    }

    private static SparkWorkloads withDriverStartTimeout(String value) {
        AfonPropertyProvider properties = mock(AfonPropertyProvider.class);
        when(properties.getValue(SPARK_DRIVER_START_TIMEOUT, "")).thenReturn(value);
        return new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "https://oidc.example/realms/polaris",
                                  Optional.empty(), SparkWorkloads.driverStartTimeout(properties));
    }

    @Test
    void theDriverHasFiveMinutesToStartByDefaultWithoutReplacingADeployedSparkConnect() {
        SparkWorkloads workloads = withDriverStartTimeout("  ");

        assertThat(workloads.startConnectCommand())
            .contains("\"applicationTolerations\":{\"applicationTimeoutConfig\":{\"driverStartTimeoutMillis\":300000}}");
        assertThat(workloads.connectTriggers()).containsOnlyKeys("clusterName");
    }

    @Test
    void aConfiguredDriverStartTimeoutIsAppliedAndReplacesSparkConnect() {
        SparkWorkloads workloads = withDriverStartTimeout("30m");

        assertThat(workloads.startConnectCommand()).contains("\"driverStartTimeoutMillis\":1800000");
        assertThat(workloads.connectTriggers()).containsEntry("driverStartTimeout", "1800000");
    }

    @Test
    void theDriverStartTimeoutMustBeADurationLongerThanZero() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> withDriverStartTimeout("0s")).isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> withDriverStartTimeout("30")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theRealmMustBeAnHttpsUrl() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "http://oidc.example/realms/polaris"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aProjectStacksSparkConnectRequiresWhatItsTokensMustCarry() {
        String command = new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "https://oidc.example/realms/polaris",
                                            Optional.of(new ProjectTrust("xyz-2026-0001-tre", "mfa", "xyz-2026-0001")))
            .startConnectCommand();

        assertThat(command)
            .contains("\"" + AUDIENCE_CONF + "\":\"xyz-2026-0001-tre\"")
            .contains("\"" + ACR_CONF + "\":\"mfa\"")
            .contains("\"" + AZP_CONF + "\":\"xyz-2026-0001-tre\"")
            .contains("\"" + PROJECT_CONF + "\":\"xyz-2026-0001\"");
    }

    @Test
    void anotherStacksSparkConnectRequiresOnlyATokenOfTheRealm() {
        String command = new SparkWorkloads(new SparkNames("emrys"), DockerImageResolver.asDefined(), "https://oidc.example/realms/polaris")
            .startConnectCommand();

        assertThat(command).doesNotContain(AUDIENCE_CONF, ACR_CONF, AZP_CONF, PROJECT_CONF);
    }
}
