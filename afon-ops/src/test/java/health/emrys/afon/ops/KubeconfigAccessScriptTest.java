package health.emrys.afon.ops;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code kubeconfig_check_access}, which the {@code <cloud>-update-kube-config} scripts end with, says if the signed-in user cannot use the cluster and what an admin
 * can run to give access: run here by bash with {@code kubectl} and the CLIs of the clouds that say what the test tells them to, so that nothing reaches a cluster.
 */
class KubeconfigAccessScriptTest {

    private static final Path ROOT = Path.of("..").toAbsolutePath().normalize();

    @TempDir
    Path dir;

    private Path bin;

    private record Result(int status, String output) {
    }

    @BeforeEach
    void stubTheCommands() throws IOException {
        bin = Files.createDirectories(dir.resolve("bin"));
        Files.createDirectories(dir.resolve("kube"));
        Files.writeString(dir.resolve("kube/aws-full.config"), "config\n");
    }

    private void stub(String name, String body) throws IOException {
        Path file = bin.resolve(name);
        Files.deleteIfExists(file);
        Files.writeString(file, "#!/usr/bin/env bash\n" + body + "\n");
        Files.setPosixFilePermissions(file, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE));
    }

    /** What kubectl says to {@code auth can-i}, and its exit status. */
    private void kubectl(int status, String says) throws IOException {
        stub("kubectl", "echo '" + says + "'\nexit " + status);
    }

    private Result check(String cloud) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder("bash", "-c", "source \"$AFON_ROOT/scripts/kube/kubeconfig-source.sh\"; kubeconfig_check_access " + cloud + " aws-full")
            .redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
        builder.environment().put("PATH", bin + ":" + System.getenv("PATH"));
        builder.environment().put("AFON_ROOT", ROOT.toString());
        builder.environment().put("AFON_CDKTF", dir.toString());
        builder.environment().put("STACK_CLUSTER_NAME", "full-cvd-2026-cluster");
        builder.environment().put("AWS_REGION", "eu-west-2");
        builder.environment().put("AZURE_RESOURCE_GROUP", "rg-1");
        builder.environment().put("GCP_PROJECT_ID", "proj-1");
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Result(process.waitFor(), output);
    }

    /** With --dry-run, the scripts that write a kubeconfig say what they would write, and write nothing nor call the cloud. */
    @Test
    void theScriptsThatWriteAKubeconfigOnlySayWhatTheyWouldWriteWithDryRun() throws Exception {
        Path home = Files.createDirectories(dir.resolve("home/config"));
        Files.writeString(home.resolve("afon.properties"), "CLUSTER_NAME=cvd-2026-cluster\nAWS_REGION=eu-west-2\nAZURE_RESOURCE_GROUP=rg-1\n"
                                                           + "GCP_PROJECT_ID=p1\nGCP_REGION=europe-west2\n");
        for (String name : List.of("afon-aws", "afon-azure", "afon-gcp", "catalogs", "catalogs-aws", "catalogs-azure", "catalogs-gcp")) {
            Files.writeString(home.resolve(name + ".properties"), "");
        }
        Path calls = dir.resolve("calls");
        for (String cli : List.of("aws", "az", "gcloud", "kubectl", "kubelogin")) {
            stub(cli, "echo \"" + cli + " $*\" >> '" + calls + "'");
        }
        Files.delete(dir.resolve("kube/aws-full.config"));
        Files.delete(dir.resolve("kube"));

        for (String cloud : List.of("aws", "azure", "gcp")) {
            ProcessBuilder builder = new ProcessBuilder("bash", ROOT.resolve("scripts/" + cloud + "/update-kube-config.sh").toString(), cloud + "-full", "--dry-run")
                .redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
            builder.environment().put("PATH", bin + ":" + System.getenv("PATH"));
            builder.environment().put("AFON_ROOT", ROOT.toString());
            builder.environment().put("AFON_HOME", dir.resolve("home").toString());
            builder.environment().put("AFON_CDKTF", dir.toString());
            Process process = builder.start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

            assertThat(process.waitFor()).as(output).isZero();
            assertThat(output).contains("Would write the kubeconfig of " + cloud + "-full, " + dir.resolve("kube/" + cloud + "-full.config") + ", for the ")
                              .doesNotContain("export KUBECONFIG");
        }
        assertThat(dir.resolve("kube")).doesNotExist();
        assertThat(calls).doesNotExist();
    }

    @Test
    void saysNothingIfTheUserCanUseTheCluster() throws Exception {
        kubectl(0, "yes");

        Result result = check("aws");

        assertThat(result.status()).isZero();
        assertThat(result.output()).isEmpty();
    }

    @Test
    void saysNothingWithoutAKubeconfig() throws Exception {
        kubectl(1, "no");
        Files.delete(dir.resolve("kube/aws-full.config"));

        assertThat(check("aws").output()).isEmpty();
    }

    @Test
    void saysHowToGiveAccessOnAwsToTheUserWhoIsSignedIn() throws Exception {
        kubectl(1, "error: You must be logged in to the server (Unauthorized)");
        stub("aws", "echo arn:aws:iam::418295715997:user/philliphenry");

        Result result = check("aws");

        assertThat(result.status()).isZero();
        assertThat(result.output()).contains("WARNING: You cannot use the cluster full-cvd-2026-cluster with kubectl: error: You must be logged in to the server (Unauthorized)")
            .contains("aws eks create-access-entry --cluster-name full-cvd-2026-cluster --region eu-west-2 --principal-arn arn:aws:iam::418295715997:user/philliphenry")
            .contains("aws eks associate-access-policy --cluster-name full-cvd-2026-cluster --region eu-west-2 --principal-arn arn:aws:iam::418295715997:user/philliphenry")
            .contains("cluster-access-policy/AmazonEKSClusterAdminPolicy --access-scope type=cluster")
            .contains("AWS_CLUSTER_ADMINS");
    }

    @Test
    void givesTheRoleThatASessionAssumesNotTheSession() throws Exception {
        kubectl(1, "no");
        stub("aws", "echo arn:aws:sts::418295715997:assumed-role/DeployerRole/session-1");

        assertThat(check("aws").output()).contains("--principal-arn arn:aws:iam::418295715997:role/DeployerRole")
                                         .doesNotContain("session-1");
    }

    @Test
    void saysHowToGiveAccessOnAzureAndGcp() throws Exception {
        kubectl(1, "Error from server (Forbidden): selfsubjectaccessreviews is forbidden");
        stub("az", "echo phillip@emrys.health");
        stub("gcloud", "echo phillip@emrys.health");

        assertThat(check("azure").output())
            .contains("az role assignment create --role \"Azure Kubernetes Service RBAC Cluster Admin\" --assignee phillip@emrys.health")
            .contains("az aks show --resource-group rg-1 --name full-cvd-2026-cluster");
        assertThat(check("gcp").output())
            .contains("gcloud projects add-iam-policy-binding proj-1 --member=\"user:phillip@emrys.health\" --role=\"roles/container.admin\"");

        stub("gcloud", "echo deployer@proj-1.iam.gserviceaccount.com");
        assertThat(check("gcp").output()).contains("--member=\"serviceAccount:deployer@proj-1.iam.gserviceaccount.com\"");
    }

    @Test
    void saysItCouldNotCheckRatherThanThatThereIsNoAccessIfTheClusterIsNotReached() throws Exception {
        kubectl(1, "Unable to connect to the server: dial tcp: lookup x: no such host");

        Result result = check("aws");

        assertThat(result.status()).isZero();
        assertThat(result.output()).contains("WARNING: Could not check that you can use the cluster full-cvd-2026-cluster with kubectl: Unable to connect to the server")
                                   .doesNotContain("create-access-entry");
    }
}
