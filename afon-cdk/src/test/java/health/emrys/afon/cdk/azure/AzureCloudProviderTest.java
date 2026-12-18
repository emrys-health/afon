package health.emrys.afon.cdk.azure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import health.emrys.afon.cdk.SynthesisSupport;
import health.emrys.afon.config.StackId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AzureCloudProviderTest {

    @Test
    void givesLokiTheEndpointsOfTheConnectionStringWithNoSlashAtTheEndForItAddsOneBeforeTheContainer() {
        String full = "DefaultEndpointsProtocol=https;EndpointSuffix=core.windows.net;AccountName=acct;AccountKey=a/b+c==;"
                      + "BlobEndpoint=https://acct.blob.core.windows.net/;FileEndpoint=https://acct.file.core.windows.net/";

        assertThat(AzureCloudProvider.lokiConnectionString(full))
            .isEqualTo("DefaultEndpointsProtocol=https;EndpointSuffix=core.windows.net;AccountName=acct;AccountKey=a/b+c==;"
                       + "BlobEndpoint=https://acct.blob.core.windows.net;FileEndpoint=https://acct.file.core.windows.net");
        String shortForm = "DefaultEndpointsProtocol=https;AccountName=acct;AccountKey=key/==;EndpointSuffix=core.windows.net";
        assertThat(AzureCloudProvider.lokiConnectionString(shortForm)).isEqualTo(shortForm);
    }


    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void tlsSecretNamesMatchIssueCertScript() {
        assertThat(AzureCloudProvider.tlsSecretNames("polaris.example.com"))
            .containsExactly("polaris-example-com-tls-crt", "polaris-example-com-tls-key");
    }

    @Test
    void restoreCommandReadsSecretsFromKeyVault() {
        String command = AzureCloudProvider.restoreCachedCertCommand("my-vault", new String[]{"a-tls-crt", "a-tls-key"}, "polaris-tls");
        assertThat(command).contains("--vault-name 'my-vault' --name 'a-tls-crt'")
                           .contains("--vault-name 'my-vault' --name 'a-tls-key'")
                           .contains("kubectl create secret generic polaris-tls")
                           .contains("kubectl apply --server-side")
                           .contains("kubectl annotate secret polaris-tls")
                           .contains("cert-manager.io/issuer-name=letsencrypt-prod")
                           // so that cert-manager has the secret in its cache when it first checks the certificate
                           .contains("kubectl label secret polaris-tls --overwrite controller.cert-manager.io/fao=true");
    }

    /**
     * The node pool may be separated by commas, which are safe where the properties file is sourced by a shell, or by the
     * semicolons that the property used before, which are not.
     */
    @Test
    void nodePoolPairsMayBeSeparatedByCommasOrSemicolons() {
        Map<String, String> expected = Map.of("vmSize", "Standard_D4s_v6", "nodeCount", "2");

        assertThat(AzureCloudProvider.parseNodePoolConfig("vmSize:Standard_D4s_v6,nodeCount:2")).isEqualTo(expected);
        assertThat(AzureCloudProvider.parseNodePoolConfig("vmSize:Standard_D4s_v6;nodeCount:2")).isEqualTo(expected);
        assertThat(AzureCloudProvider.parseNodePoolConfig(" vmSize : Standard_D4s_v6 , nodeCount : 2 ")).isEqualTo(expected);
        assertThat(AzureCloudProvider.parseNodePoolConfig("nodeCount:4")).containsExactly(Map.entry("nodeCount", "4"));
        assertThat(AzureCloudProvider.parseNodePoolConfig("")).isEmpty();
    }

    /**
     * The identity running tofu may be a user, a service principal or a managed identity, so the principal type of its
     * cluster admin role is left for Azure to resolve from the object id, rather than being fixed to a user.
     * Synthesised from the template config, so independent of the developer's own afon home.
     */
    @Test
    void theDeployerPrincipalTypeIsLeftForAzureToResolve(@TempDir Path dir) throws Exception {
        JsonNode plan = JSON.readTree(SynthesisSupport.synthesise(StackId.parse("azure-full"), dir, Map.of()));

        JsonNode admin = clusterAdmin(plan);
        assertThat(admin.isMissingNode()).isFalse();
        assertThat(admin.path("role_definition_name").asText()).isEqualTo("Azure Kubernetes Service RBAC Cluster Admin");
        assertThat(admin.path("principal_id").asText()).contains("data.azurerm_client_config.");
        assertThat(admin.has("principal_type")).isFalse();
    }

    @Test
    void eachClusterAdminOfTheConfigHasTheClusterAdminRoleByItsObjectId(@TempDir Path dir, @TempDir Path other) throws Exception {
        String first = "11111111-1111-1111-1111-111111111111";
        String second = "22222222-2222-2222-2222-222222222222";
        JsonNode with = JSON.readTree(SynthesisSupport.synthesise(StackId.parse("azure-full"), dir, Map.of("AZURE_CLUSTER_ADMINS", first + ", " + second + "," + first)));

        List<String> principals = new ArrayList<>();
        for (var entry : with.path("resource").path("azurerm_role_assignment").properties()) {
            if (entry.getKey().contains("cluster-admin-")) {
                assertThat(entry.getValue().path("role_definition_name").asText()).isEqualTo("Azure Kubernetes Service RBAC Cluster Admin");
                assertThat(entry.getValue().has("principal_type")).isFalse();
                principals.add(entry.getValue().path("principal_id").asText());
            }
        }
        assertThat(principals).containsExactlyInAnyOrder(first, second);
        // and the deployer still has its own
        assertThat(clusterAdmin(with).isMissingNode()).isFalse();

        JsonNode without = JSON.readTree(SynthesisSupport.synthesise(StackId.parse("azure-full"), other, Map.of()));
        assertThat(without.path("resource").path("azurerm_role_assignment").properties().stream().filter(e -> e.getKey().contains("cluster-admin-"))).isEmpty();
    }

    @Test
    void registryNameIsThatOfTheAcrOrEmpty() {
        assertThat(AzureCloudProvider.registryName("myacr.azurecr.io/emrys")).isEqualTo("myacr");
        assertThat(AzureCloudProvider.registryName(" myacr.azurecr.io ")).isEqualTo("myacr");
        assertThat(AzureCloudProvider.registryName("123.dkr.ecr.eu-west-1.amazonaws.com/emrys")).isEmpty();
        assertThat(AzureCloudProvider.registryName("")).isEmpty();
    }

    @Test
    void theKubeletPullsFromTheAcrOfTheImageRegistryOnly(@TempDir Path dir, @TempDir Path other) throws Exception {
        JsonNode without = JSON.readTree(SynthesisSupport.synthesise(StackId.parse("azure-full"), dir, Map.of()));
        assertThat(kubeletPull(without).isMissingNode()).isTrue();

        JsonNode with = JSON.readTree(SynthesisSupport.synthesise(StackId.parse("azure-full"), other,
                                                                   Map.of("AZURE_IMAGE_REGISTRY", "myacr.azurecr.io/emrys")));
        JsonNode pull = kubeletPull(with);
        assertThat(pull.isMissingNode()).isFalse();
        assertThat(pull.path("role_definition_name").asText()).isEqualTo("AcrPull");
        assertThat(pull.path("scope").asText()).endsWith("/providers/Microsoft.ContainerRegistry/registries/myacr");

        // so that a destroy revokes it only after the releases, whose delete hooks pull from the ACR, are uninstalled
        for (var release : with.path("resource").path("helm_release").properties()) {
            assertThat(release.getValue().path("depends_on").toString()).as(release.getKey()).contains("kubelet-acr-pull");
        }
        assertThat(with.path("resource").path("helm_release").has("kyvernoRelease")).isTrue();
    }

    private static JsonNode kubeletPull(JsonNode plan) {
        for (var entry : plan.path("resource").path("azurerm_role_assignment").properties()) {
            if (entry.getKey().contains("kubelet-acr-pull")) {
                return entry.getValue();
            }
        }
        return JSON.missingNode();
    }

    @Test
    void authRouteUsesJupyterZoneWithAuthRecordAndIdleTimeoutAnnotations(@TempDir Path dir) throws Exception {
        assertThat(AzureCloudProvider.relativeRecordName("jupyter.example.com", "jupyter.example.com")).isEqualTo("@");
        assertThat(AzureCloudProvider.relativeRecordName("auth.jupyter.example.com", "jupyter.example.com")).isEqualTo("auth");

        JsonNode plan = JSON.readTree(SynthesisSupport.synthesise(StackId.parse("azure-full"), dir, Map.of()));
        boolean sawAuthRecord = false;
        for (var entry : plan.path("resource").path("azurerm_dns_a_record").properties()) {
            if ("auth".equals(entry.getValue().path("name").asText())) {
                sawAuthRecord = true;
            }
        }
        assertThat(sawAuthRecord).isTrue();

        int matchedIngresses = 0;
        for (var entry : plan.path("resource").path("kubernetes_ingress_v1").properties()) {
            String name = entry.getValue().path("metadata").path("name").asText();
            if ("jupyter-ingress".equals(name) || "jupyter-auth-ingress".equals(name)) {
                matchedIngresses++;
                JsonNode annotations = entry.getValue().path("metadata").path("annotations");
                assertThat(annotations.path("nginx.ingress.kubernetes.io/proxy-read-timeout").asText()).isEqualTo("3600");
                assertThat(annotations.path("nginx.ingress.kubernetes.io/proxy-send-timeout").asText()).isEqualTo("3600");
            }
        }
        assertThat(matchedIngresses).isEqualTo(2);
    }

    private static JsonNode clusterAdmin(JsonNode plan) {
        for (var entry : plan.path("resource").path("azurerm_role_assignment").properties()) {
            if (entry.getKey().contains("tofu-cluster-admin")) {
                return entry.getValue();
            }
        }
        return JSON.missingNode();
    }

}
