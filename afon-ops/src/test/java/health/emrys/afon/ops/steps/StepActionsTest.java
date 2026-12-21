package health.emrys.afon.ops.steps;

import com.sun.net.httpserver.HttpServer;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.StackId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static health.emrys.afon.config.AfonCloud.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StepActionsTest {

    @TempDir
    Path cdktfDir;

    /**
     * The commands run, eg {@code tofu destroy --auto-approve}.
     */
    private final List<String> commands = new ArrayList<>();

    private final StepActions actions = new StepActions() {
        @Override
        public int run(String command, Path path, OutputStream stdOut, String... args) {
            commands.add(command + " " + String.join(" ", args));
            return 0;
        }

        @Override
        public int run(String command, Path path, OutputStream stdOut, OutputStream stdErr, String... args) {
            return run(command, path, stdOut, args);
        }

        @Override
        protected Optional<String> clusterProblem(StackId stackId) {
            return Optional.ofNullable(clusterProblem);
        }
    };

    /** What is wrong with the cluster of any stack, or {@code null} if nothing */
    private String clusterProblem;

    @Test
    void findsTheReleasesThatTofuFailedToDelete() {
        assertThat(StepActions.failedReleases("""
            Error: failed to delete release: prometheusRelease
            Error: failed to delete release: kyverno-1.x
            Error: failed to delete release: prometheusRelease
            """)).containsExactly("prometheusRelease", "kyverno-1.x");
        // as tofu prints it: wrapped, and each line boxed
        assertThat(StepActions.failedReleases("""
            │ Error: Error uninstalling release
            │\s
            │ Unable to uninstall Helm release kube-prometheus-stack: failed to delete
            │ release: kube-prometheus-stack
            ╵
            """)).containsExactly("kube-prometheus-stack");
        assertThat(StepActions.failedReleases("Error: something else")).isEmpty();
        assertThat(StepActions.failedReleases(null)).isEmpty();
    }

    @Test
    void namesTheResourcesStillBeingDestroyed() {
        String stuck = StepActions.stuckResources("""
            aws_eks_cluster.main: Destroying... [id=c1]
            aws_eks_cluster.main: Destruction complete after 3s
            aws_ebs_volume.retained: Destroying... [id=vol-1]
            aws_ebs_volume.retained: Still destroying... [id=vol-1, 10s elapsed]
            Error: VolumeInUse: vol-1 is attached to i-2
            """);

        assertThat(stuck).contains("aws_ebs_volume.retained [id=vol-1]").doesNotContain("aws_eks_cluster")
            .contains("VolumeInUse: vol-1 is attached to i-2");
        assertThat(StepActions.stuckResources("nothing here")).isEmpty();
        assertThat(StepActions.stuckResources(null)).isEmpty();
    }

    @Test
    void summarisesWhyHelmFailedToUninstall() {
        String output = """
            Program [helm, uninstall, x] failed with Exception: , last 7000 lines of console:
            level=DEBUG msg="uninstall: Failed to delete release" error="[unable to build kubernetes objects for delete: [resource mapping not found for name: \\"a\\" namespace: \\"default\\" from \\"\\": no matches for kind \\"Alertmanager\\" in version \\"monitoring.coreos.com/v1\\"\\nensure CRDs are installed first, resource mapping not found for name: \\"b\\" namespace: \\"default\\" from \\"\\": no matches for kind \\"PrometheusRule\\" in version \\"monitoring.coreos.com/v1\\"\\nensure CRDs are installed first, unable to recognize no matches for kind \\"PrometheusRule\\" in version \\"monitoring.coreos.com/v1\\"]]"
            Error: failed to delete release: x
            """;

        assertThat(StepActions.helmFailureSummary(output))
            .isEqualTo("    no matches for kind Alertmanager, PrometheusRule in version monitoring.coreos.com/v1: their CRDs are gone, "
                       + "so helm cannot build the objects to delete (ensure CRDs are installed first)");
        assertThat(StepActions.helmFailureSummary("Program [helm] failed\nError: boom")).isEqualTo("    Error: boom");
    }

    @Test
    void offersToRemoveAFailedReleaseFromTheTofuState() throws IOException {
        Path tfState = cdktfDir.resolve("terraform.aws-full.tfstate");
        Files.writeString(tfState, """
            {"resources": [{"mode": "managed", "type": "helm_release", "name": "prometheusRelease",
              "instances": [{"attributes": {"name": "kube-prometheus-stack", "namespace": "default"}}]}]}
            """);

        List<String> addresses = StepActions.failedReleaseAddresses(
            "│ Unable to uninstall Helm release kube-prometheus-stack: failed to delete\n│ release: kube-prometheus-stack", tfState);

        assertThat(addresses).containsExactly("helm_release.prometheusRelease");
        assertThat(StepActions.stateRemoval("aws-full", addresses))
            .contains("afon-cli.sh tofu-state aws-full rm 'helm_release.prometheusRelease'");
        assertThat(StepActions.stateRemoval("aws-full", List.of())).isEmpty();
        assertThat(StepActions.failedReleaseAddresses("Error: something else", tfState)).isEmpty();
    }

    @Test
    void endsAFailureWithHowToRecoverWithoutTheCluster() {
        assertThat(StepActions.recovery("aws-full")).endsWith("""
            afon-cli.sh aws-cluster-cleanup aws-full --force
            That keeps the retained disk, which a new cluster of the same name picks up, and moves the tofu state aside.
            """);
    }

    @Test
    void doesNotTakePlannedDetachSettingsForVolumesInUse() {
        assertThat(StepActions.stuckResources("  - force_detach_policies = false -> null\n")).isEmpty();
        assertThat(StepActions.stuckResources("Error: VolumeInUse: vol-1 is attached to i-2\n")).contains("vol-1");
    }

    @Test
    void doesNotTakeRefreshedAttachmentsForVolumesInUse() {
        assertThat(StepActions.stuckResources("""
            aws_iam_role_policy_attachment.x: Refreshing state... [id=r/arn]
            """)).isEmpty();
    }

    @Test
    void asksHelmWhyAReleaseFailedToBeDeleted() throws IOException {
        Path stackDir = createDirs("stacks/aws-keycloak").get(0);
        Path tfState = cdktfDir.resolve("terraform.aws-keycloak.tfstate");
        Files.writeString(tfState, """
            {"resources": [{"mode": "managed", "type": "helm_release", "name": "prometheusRelease",
              "instances": [{"attributes": {"name": "prometheus", "namespace": "monitoring"}}]}]}
            """);

        String explanation = actions.explainFailedReleases("Error: failed to delete release: prometheus", stackDir, tfState);

        assertThat(commands).hasSize(1);
        assertThat(commands.get(0)).startsWith("helm uninstall prometheus --namespace monitoring --kubeconfig ").endsWith("--debug");
        assertThat(explanation).contains("Helm release prometheus (namespace monitoring)");
    }

    @Test
    void refusesToDestroyAStackWhoseClusterIsUnhealthy() {
        clusterProblem = "its API server cannot be reached";

        assertThatThrownBy(() -> actions.checkClusterHealthy(StackId.parse("aws-keycloak")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("cluster of stack aws-keycloak cannot be used to delete it: its API server cannot be reached")
            .hasMessageContaining("afon-cli.sh aws-cluster-cleanup aws-keycloak --force");
    }

    @Test
    void destroysAStackWhoseClusterIsHealthy() {
        clusterProblem = null;

        actions.checkClusterHealthy(StackId.parse("aws-keycloak"));
    }

    @Test
    void canFindStacksInCloudFromStackDirsAndTfStates() throws IOException {
        createDirs("stacks/aws", "stacks/aws-keycloak", "stacks/azure-polaris", "stacks/awsome");
        createFiles("terraform.aws.tfstate", "terraform.aws-polaris.tfstate", "terraform.aws-polaris.tfstate.backup",
                    "terraform.aws-keycloak.tfstate", "terraform.gcp-polaris.tfstate");

        assertThat(StepActions.stackNamesIn(AWS, cdktfDir)).containsExactly("aws", "aws-keycloak", "aws-polaris");
        assertThat(StepActions.stackNamesIn(AZURE, cdktfDir)).containsExactly("azure-polaris");
        assertThat(StepActions.stackNamesIn(GCP, cdktfDir)).containsExactly("gcp-polaris");
    }

    @Test
    void onlyStacksWithTfStateAreDeployed() throws IOException {
        createDirs("stacks/aws", "stacks/gcp", "stacks/aws-keycloak", "stacks/aws-polaris");
        createFiles("terraform.aws-keycloak.tfstate", "terraform.gcp.tfstate");

        assertThat(actions.deployedStackNames(List.of("aws", "aws-keycloak", "aws-polaris"), cdktfDir))
            .containsExactly("aws-keycloak");
        assertThat(actions.deployedStackNames(List.of("gcp"), cdktfDir)).containsExactly("gcp");
    }

    @Test
    void canFindNoStacksInEmptyOrMissingCdktfDir() throws IOException {
        assertThat(StepActions.stackNamesIn(AWS, cdktfDir)).isEmpty();
        assertThat(StepActions.stackNamesIn(AWS, cdktfDir.resolve("missing"))).isEmpty();
    }

    @Test
    void canDeleteStackWithTfState() throws IOException {
        Path stackDir = createDirs("stacks/aws-keycloak").get(0);
        Path tfState = createFiles("terraform.aws-keycloak.tfstate").get(0);

        actions.deleteStack(stackDir, tfState, 1, OutputStream.nullOutputStream());

        assertThat(commands).containsExactly("tofu init", "tofu destroy --auto-approve");
        assertThat(stackDir).doesNotExist();
        assertThat(tfState).doesNotExist();
    }

    @Test
    void deletingStackKeepsWhatOutlivesIt() throws IOException {
        Path stackDir = createDirs("stacks/aws-full").get(0);
        Path tfState = createFiles("terraform.aws-full.tfstate").get(0);
        Files.writeString(stackDir.resolve("cdk.tf.json"), """
            {"resource": {
              "aws_ebs_volume": {"retained_gitea_volume": {"lifecycle": {"prevent_destroy": true}}},
              "aws_eks_cluster": {"cluster": {"lifecycle": {"prevent_destroy": false}}},
              "helm_release": {"gitea": {}}
            }}""");

        actions.deleteStack(stackDir, tfState, 1, OutputStream.nullOutputStream());

        assertThat(commands).containsExactly("tofu init",
                                             "tofu destroy --auto-approve -exclude=aws_ebs_volume.retained_gitea_volume");
    }

    /**
     * The kind of identity deploying to Azure is logged, read from {@code az account show}, whether a user, a service
     * principal or a managed identity.
     */
    @Test
    void describesTheAzureDeployer() {
        assertThat(StepActions.describeAzureDeployer("user\nuser@example.com\n")).isEqualTo("user user@example.com");
        assertThat(StepActions.describeAzureDeployer("servicePrincipal\n0000-1111\n")).isEqualTo("servicePrincipal 0000-1111");
        assertThat(StepActions.describeAzureDeployer("servicePrincipal\nuserAssignedIdentity\n"))
            .isEqualTo("servicePrincipal userAssignedIdentity");
    }

    @Test
    void toleratesMissingAzureDeployerOutput() {
        assertThat(StepActions.describeAzureDeployer("")).isEqualTo("an unknown identity");
        assertThat(StepActions.describeAzureDeployer("null\nnull\n")).isEqualTo("an unknown identity");
        assertThat(StepActions.describeAzureDeployer("user\n")).isEqualTo("user");
    }

    private static final String STATE_WITH_RESOURCES = """
        {"version": 4, "resources": [
          {"mode": "data", "type": "aws_region", "name": "current", "instances": [{"attributes": {}}]},
          {"mode": "managed", "type": "aws_ebs_volume", "name": "retained_gitea_volume", "instances": [{"attributes": {}}]},
          {"mode": "managed", "type": "aws_vpc", "name": "eksVpc", "instances": [{"attributes": {}}]},
          {"mode": "managed", "type": "aws_eks_cluster", "name": "eksCluster", "instances": [{"attributes": {}}]},
          {"module": "module.net", "mode": "managed", "type": "aws_subnet", "name": "private", "instances": [{"attributes": {}}]},
          {"mode": "managed", "type": "aws_route_table", "name": "gone", "instances": []}
        ]}""";

    @Test
    void doesNotDeleteTheStateOrTheStackDirIfTofuLeftResourcesInIt() throws IOException {
        // eg tofu saying "0 destroyed" while the state still lists what was deployed
        Path stackDir = createDirs("stacks/aws-full").get(0);
        Path tfState = createFiles("terraform.aws-full.tfstate").get(0);
        Files.writeString(tfState, STATE_WITH_RESOURCES);

        assertThatThrownBy(() -> actions.deleteStack(stackDir, tfState, 1, OutputStream.nullOutputStream()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("still has 4 resource(s)")
            .hasMessageContaining("aws_vpc.eksVpc")
            .hasMessageContaining("aws_eks_cluster.eksCluster")
            .hasMessageContaining("module.net.aws_subnet.private")
            .hasMessageContaining("tofu state list");

        assertThat(stackDir).exists();
        assertThat(tfState).exists();
    }

    @Test
    void deletesTheStateWhenOnlyWhatOutlivesTheStackIsLeftInIt() throws IOException {
        Path stackDir = createDirs("stacks/aws-full").get(0);
        Path tfState = createFiles("terraform.aws-full.tfstate").get(0);
        Files.writeString(stackDir.resolve("cdk.tf.json"), """
            {"resource": {"aws_ebs_volume": {"retained_gitea_volume": {"lifecycle": {"prevent_destroy": true}}}}}""");
        Files.writeString(tfState, """
            {"version": 4, "resources": [
              {"mode": "data", "type": "aws_region", "name": "current", "instances": [{"attributes": {}}]},
              {"mode": "managed", "type": "aws_ebs_volume", "name": "retained_gitea_volume", "instances": [{"attributes": {}}]}
            ]}""");

        actions.deleteStack(stackDir, tfState, 1, OutputStream.nullOutputStream());

        assertThat(stackDir).doesNotExist();
        assertThat(tfState).doesNotExist();
    }

    @Test
    void doesNotDeleteAStateThatCannotBeRead() throws IOException {
        Path stackDir = createDirs("stacks/aws-full").get(0);
        Path tfState = createFiles("terraform.aws-full.tfstate").get(0);
        Files.writeString(tfState, "this is not json");

        assertThatThrownBy(() -> actions.deleteStack(stackDir, tfState, 1, OutputStream.nullOutputStream()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Could not read the tofu state");

        assertThat(stackDir).exists();
        assertThat(tfState).exists();
    }

    @Test
    void canDeleteStackWithoutTfStateWithoutRunningTofu() throws IOException {
        Path stackDir = createDirs("stacks/aws-keycloak").get(0);

        actions.deleteStack(stackDir, cdktfDir.resolve("terraform.aws-keycloak.tfstate"), 1, OutputStream.nullOutputStream());

        assertThat(commands).isEmpty();
        assertThat(stackDir).doesNotExist();
    }

    @Test
    void cannotDeleteStackWithTfStateButNoStackDir() throws IOException {
        Path tfState = createFiles("terraform.aws-keycloak.tfstate").get(0);

        assertThatThrownBy(() -> actions.deleteStack(cdktfDir.resolve("stacks/aws-keycloak"), tfState, 1,
                                                     OutputStream.nullOutputStream()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("validate-stack");
        assertThat(commands).isEmpty();
        assertThat(tfState).exists();
    }

    @Test
    void refusesToDeleteAnyStackIfOneMustBeKept() {
        StackFilter filter = new StackFilter(
            "stacks conflicting with aws-polaris", name -> true,
            name -> switch (name) {
                case "aws-polaris" -> null;
                case "aws-unknown" -> new StackFilter.Refusal("stack aws-unknown is running, whose resources are unknown", null);
                default -> new StackFilter.Refusal("stack " + name + " is running and already deploys Polaris at x (X)",
                                                   "afon-cli.sh manage-stack delete " + name);
            },
            StackId.parse("aws-polaris"));
        actions.checkNoRefusal(filter, List.of("aws-polaris"));
        assertThatThrownBy(() -> actions.checkNoRefusal(filter, List.of("aws-polaris", "aws-full")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage(String.format("""
                Cannot deploy aws-polaris, as stack aws-full is running and already deploys Polaris at x (X).
                To deploy aws-polaris, delete it first:
                    afon-cli.sh manage-stack delete aws-full
                or rerun with --replace to delete it as part of this run."""));
        assertThatThrownBy(() -> actions.checkNoRefusal(filter, List.of("aws-unknown")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageEndingWith("To deploy aws-polaris, rerun with --replace to delete it as part of this run.");
        assertThat(commands).isEmpty();
    }

    @Test
    void canCheckUrlAnswers() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/up", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.createContext("/missing", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        String url = "http://localhost:" + server.getAddress().getPort();
        try {
            actions.checkAnswers(url + "/up", "Deploy it first");
            assertThatThrownBy(() -> actions.checkAnswers(url + "/missing", "Deploy it first"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(url + "/missing answered 404. Deploy it first");
        } finally {
            server.stop(0);
        }
        assertThatThrownBy(() -> actions.checkAnswers(url + "/up", "Deploy it first"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageStartingWith(url + "/up cannot be reached")
            .hasMessageEndingWith("Deploy it first");
    }

    /** The fake token calls that a fake Polaris answers with the statuses given, the last one repeating. */
    private static HttpServer polarisAnswering(List<Integer> calls, Integer... statuses) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/api/management/v1/catalogs", exchange -> {
            int status = statuses[Math.min(calls.size(), statuses.length - 1)];
            calls.add(status);
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        return server;
    }

    private static StepActions actionsForwardingTo(HttpServer server) {
        return new StepActions() {
            @Override
            protected void withPortForward(AfonCloud cloud, AfonPropertyProvider properties, String podLabel, int podPort,
                                           PortForwardCall call) throws Exception {
                call.run("localhost:" + server.getAddress().getPort());
            }
        };
    }

    @Test
    void waitsForPolarisToAnswerSeveralTimesInARow() throws Throwable {
        List<Integer> calls = new ArrayList<>();
        HttpServer server = polarisAnswering(calls, 401, 401, 503, 403, 401);
        try {
            Step wait = actionsForwardingTo(server).waitOnPolarisAnswering(AWS, null, true, 3, 10_000, 1);
            wait.getFunction().run();
            // the two 401s before the 503 and the 403 do not count
            assertThat(calls).containsExactly(401, 401, 503, 403, 401, 401, 401);
            assertThat(wait.isCallingPolaris()).isTrue();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void failsIfPolarisDoesNotKeepAnswering() throws Exception {
        HttpServer server = polarisAnswering(new ArrayList<>(), 503);
        try {
            Step wait = actionsForwardingTo(server).waitOnPolarisAnswering(AWS, null, true, 3, 50, 10);
            assertThatThrownBy(() -> wait.getFunction().run())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Polaris is not ready: it still does not keep answering through a port-forward to its pod")
                .hasMessageContaining("answered 503");
        } finally {
            server.stop(0);
        }
    }

    private List<Path> createDirs(String... dirs) throws IOException {
        List<Path> paths = new ArrayList<>();
        for (String dir : dirs) {
            paths.add(Files.createDirectories(cdktfDir.resolve(dir)));
        }
        return paths;
    }

    private List<Path> createFiles(String... files) throws IOException {
        List<Path> paths = new ArrayList<>();
        for (String file : files) {
            paths.add(Files.createFile(cdktfDir.resolve(file)));
        }
        return paths;
    }

}
