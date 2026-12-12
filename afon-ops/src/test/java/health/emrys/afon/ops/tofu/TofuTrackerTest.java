package health.emrys.afon.ops.tofu;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** The resources that an interrupted apply started to create, but that its state does not record, are named. */
class TofuTrackerTest {

    private static final String OUTPUT = """
        \u001B[0m\u001B[1mazurerm_virtual_network.vnet: Creating...\u001B[0m
        azurerm_kubernetes_cluster.aks: Creating...
        azurerm_subnet.nodes[0]: Creating...
        azurerm_subnet.nodes[0]: Creation complete after 5s
        azurerm_role_assignment.pull: Refreshing state...
        """;

    @TempDir
    Path cdktf;

    private TofuTracker tracker() throws IOException {
        Path stackDir = Files.createDirectories(cdktf.resolve("stacks/azure-keycloak"));
        Files.writeString(stackDir.resolve("cdk.tf.json"),
            "{\"resource\": {\"azurerm_kubernetes_cluster\": {\"aks\": {\"name\": \"full-cluster\"}}}}");
        TofuTracker tracker = new TofuTracker(stackDir);
        tracker.write(OUTPUT.getBytes(StandardCharsets.UTF_8));
        return tracker;
    }

    @Test
    void namesWhatWasStartedButIsNotInTheState() throws Exception {
        TofuTracker tracker = tracker();
        Files.writeString(cdktf.resolve("terraform.azure-keycloak.tfstate"), """
            {"resources": [{"mode": "managed", "type": "azurerm_virtual_network", "name": "vnet", "instances": [{}]},
                           {"mode": "managed", "type": "azurerm_subnet", "name": "nodes", "instances": [{}]}]}
            """);

        assertThat(tracker.unrecorded()).containsExactly("azurerm_kubernetes_cluster.aks (full-cluster)");
    }

    @Test
    void namesAllThatWasStartedWithoutAState() throws Exception {
        assertThat(tracker().unrecorded()).containsExactly("azurerm_virtual_network.vnet",
            "azurerm_kubernetes_cluster.aks (full-cluster)", "azurerm_subnet.nodes");
    }

    @Test
    void givesTheCommandThatDeletesWhatWasStartedWhenThePlanNamesWhereItIs() throws Exception {
        Path stackDir = Files.createDirectories(cdktf.resolve("stacks/azure-keycloak"));
        Files.writeString(stackDir.resolve("cdk.tf.json"), """
            {"provider": {"azurerm": [{"subscription_id": "sub-1"}]},
             "resource": {"azurerm_kubernetes_cluster": {"aks": {"name": "full-cluster", "resource_group_name": "rg"}},
                          "aws_eks_cluster": {"eks": {"name": "eks-1"}}}}""");
        TofuTracker tracker = new TofuTracker(stackDir);
        tracker.write("azurerm_kubernetes_cluster.aks: Creating...\naws_eks_cluster.eks: Creating...\n".getBytes(StandardCharsets.UTF_8));

        assertThat(tracker.unrecorded()).containsExactly(
            "azurerm_kubernetes_cluster.aks (full-cluster)\n  delete it with: az aks delete --resource-group rg --name full-cluster"
                + " --subscription sub-1 --yes",
            "aws_eks_cluster.eks (eks-1)\n  delete it with: aws eks delete-cluster --name eks-1");
    }

    @Test
    void tellsWhatTheStateHasOfTheCluster() throws Exception {
        TofuTracker tracker = tracker();
        assertThat(tracker.clusterState()).isEqualTo("The cluster full-cluster is not in the tofu state, but the cloud may be creating it.");

        Path tfState = cdktf.resolve("terraform.azure-keycloak.tfstate");
        Files.writeString(tfState, """
            {"resources": [{"mode": "managed", "type": "azurerm_kubernetes_cluster", "name": "aks",
                            "instances": [{"status": "tainted"}]}]}""");
        assertThat(tracker.clusterState())
            .isEqualTo("The cluster full-cluster is in the tofu state, marked as tainted: tofu did not finish creating it.");

        Files.writeString(tfState, """
            {"resources": [{"mode": "managed", "type": "azurerm_kubernetes_cluster", "name": "aks", "instances": [{}]}]}""");
        assertThat(tracker.clusterState()).isEqualTo("The cluster full-cluster is in the tofu state.");
    }
}
