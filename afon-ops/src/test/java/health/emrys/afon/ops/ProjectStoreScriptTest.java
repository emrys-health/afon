package health.emrys.afon.ops;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code scripts/project/store.sh} pushes the definition of a project stack to the object storage of a cloud and pulls it back by a tag: run here by bash
 * with an {@code aws} that keeps its S3 objects in a dir, so that nothing reaches a cloud.
 */
class ProjectStoreScriptTest {

    private static final Path ROOT = Path.of("..").toAbsolutePath().normalize();

    private static final String BUCKET = "afon-projects-123456789012";

    /** An aws CLI whose buckets are the dirs of $STORE_DIR, and which answers only what the store needs. */
    private static final String AWS = """
        #!/usr/bin/env bash
        S="$STORE_DIR"
        case "$1 $2" in
          "sts get-caller-identity") echo 123456789012 ;;
          "configure get") echo us-east-1 ;;
          "s3api head-bucket") [ -d "$S/$4" ] || { echo "404 Not Found" >&2; exit 1; } ;;
          "s3api create-bucket") mkdir -p "$S/$4" ;;
          "s3api put-public-access-block"|"s3api put-bucket-encryption"|"s3api put-bucket-versioning") ;;
          "s3api list-objects-v2")
            ( cd "$S/$4" && find . -type f | sed 's|^\\./||' | grep "^$6" || true ) \\
              | jq -Rn '[inputs | [., "2026-01-01T00:00:00Z"]]' ;;
          "s3 cp")
            from="$3"; to="$4"
            case "$from" in s3://*) from="$S/${from#s3://}" ;; esac
            case "$to" in s3://*) to="$S/${to#s3://}"; mkdir -p "$(dirname "$to")" ;; esac
            cp "$from" "$to" ;;
          "s3 rm") rm -f "$S/${3#s3://}" ;;
          *) echo "unexpected aws $*" >&2; exit 2 ;;
        esac
        """;

    @TempDir
    Path dir;

    private Path store;

    private record Result(int status, String output) {
    }

    @BeforeEach
    void stubAws() throws IOException {
        store = Files.createDirectories(dir.resolve("store"));
        Path bin = Files.createDirectories(dir.resolve("bin"));
        Path aws = bin.resolve("aws");
        Files.writeString(aws, AWS);
        aws.toFile().setExecutable(true);
    }

    private Path home(String name) {
        return dir.resolve(name);
    }

    private void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    /** A project stack lon in the home, with its definition, members and a secret, and what must not be stored. */
    private Path project(String home) throws IOException {
        Path project = home(home).resolve("projects/lon");
        write(project.resolve("project.yaml"), "projectStack:\n  id: lon\n");
        write(project.resolve("members.csv"), "u1,alice@emrys.health\n");
        write(project.resolve("secrets/tre.secret"), "s3cret\n");
        write(project.resolve("project.yaml.20261201.bak"), "old\n");
        write(project.resolve("home/config"), "link\n");
        return project;
    }

    private Result run(String home, String... args) throws IOException, InterruptedException {
        return run(ROOT, home, args);
    }

    private Result run(Path root, String home, String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("bash", root.resolve("scripts/project/store.sh").toString()));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
        builder.environment().put("PATH", dir.resolve("bin") + ":" + System.getenv("PATH"));
        builder.environment().put("AFON_ROOT", root.toString());
        builder.environment().put("AFON_HOME", home(home).toString());
        builder.environment().put("CLOUD", "aws");
        builder.environment().put("STORE_DIR", store.toString());
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Result(process.waitFor(), output);
    }

    private List<String> stored() throws IOException {
        Path bucket = store.resolve(BUCKET);
        if (!Files.isDirectory(bucket)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(bucket)) {
            return files.filter(Files::isRegularFile).map(file -> bucket.relativize(file).toString()).sorted().toList();
        }
    }

    @Test
    void pushStoresTheFilesTheDeployerOwnsAndNothingElse() throws Exception {
        project("a");

        Result result = run("a", "push", "lon", "v1");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(stored()).containsExactly("lon/v1/members.csv", "lon/v1/project.yaml", "lon/v1/secrets/tre.secret");
    }

    @Test
    void pullRestoresThemOnAnotherHomeReadableByTheOwnerOnly() throws Exception {
        project("a");
        run("a", "push", "lon", "v1");

        Result result = run("b", "pull", "lon", "v1");

        assertThat(result.status()).as(result.output()).isZero();
        Path pulled = home("b").resolve("projects/lon");
        assertThat(Files.readString(pulled.resolve("project.yaml"))).isEqualTo("projectStack:\n  id: lon\n");
        assertThat(Files.readString(pulled.resolve("members.csv"))).isEqualTo("u1,alice@emrys.health\n");
        assertThat(Files.readString(pulled.resolve("secrets/tre.secret"))).isEqualTo("s3cret\n");
        assertThat(Files.getPosixFilePermissions(pulled.resolve("secrets/tre.secret"))).isEqualTo(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        assertThat(pulled.resolve("project.yaml.20261201.bak")).doesNotExist();
    }

    @Test
    void pushingAgainNeedsForce() throws Exception {
        Path project = project("a");
        run("a", "push", "lon", "v1");
        write(project.resolve("members.csv"), "u1,alice@emrys.health\nu2,bob@emrys.health\n");

        Result refused = run("a", "push", "lon", "v1");
        Result forced = run("a", "push", "lon", "v1", "--force");

        assertThat(refused.status()).isNotZero();
        assertThat(refused.output()).contains("--force");
        assertThat(forced.status()).as(forced.output()).isZero();
        assertThat(Files.readString(store.resolve(BUCKET + "/lon/v1/members.csv"))).contains("bob@emrys.health");
    }

    @Test
    void pullStopsWhenFilesDifferUnlessForcedAndWritesNothingOnDryRun() throws Exception {
        Path project = project("a");
        run("a", "push", "lon", "v1");
        write(project.resolve("project.yaml"), "projectStack:\n  id: lon\n  env: dev\n");

        Result dry = run("a", "pull", "lon", "v1", "--dry-run");
        Result refused = run("a", "pull", "lon", "v1");
        Result forced = run("a", "pull", "lon", "v1", "--force");

        assertThat(dry.output()).contains("project.yaml: differs");
        assertThat(refused.status()).isNotZero();
        assertThat(refused.output()).contains("--force");
        assertThat(forced.status()).as(forced.output()).isZero();
        assertThat(Files.readString(project.resolve("project.yaml"))).isEqualTo("projectStack:\n  id: lon\n");
    }

    @Test
    void pullWritesMissingFilesAndLeavesOthersAlone() throws Exception {
        Path project = project("a");
        run("a", "push", "lon", "v1");
        Files.delete(project.resolve("members.csv"));
        write(project.resolve("secrets/other.secret"), "mine\n");

        Result result = run("a", "pull", "lon", "v1");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(project.resolve("members.csv")).exists();
        assertThat(Files.readString(project.resolve("secrets/other.secret"))).isEqualTo("mine\n");
    }

    @Test
    void listShowsTheSnapshotsAndDeleteRemovesOne() throws Exception {
        project("a");
        run("a", "push", "lon", "v1");
        run("a", "push", "lon", "v2");

        Result listed = run("a", "list", "lon");
        Result deleted = run("a", "delete", "lon", "v1");

        assertThat(listed.output()).containsPattern("lon +tre +v1 +3 files +changed").containsPattern("lon +tre +v2 +3 files +changed");
        assertThat(deleted.status()).as(deleted.output()).isZero();
        assertThat(stored()).allMatch(key -> key.startsWith("lon/v2/")).hasSize(3);
    }

    @Test
    void listShowsTheTypeOfTheProjectStack() throws Exception {
        project("a");
        write(home("a").resolve("projects/idp/project.yaml"), "projectStack:\n  id: idp\n  role: identity  # the central one\n");
        write(home("a").resolve("projects/nw/project.yaml"), "projectStack:\n  id: nw\n  role: \"data\"\nstacks:\n  data: {}\n");
        run("a", "push", "lon", "v1");
        run("a", "push", "idp", "v1");
        run("a", "push", "nw", "v1");

        Result listed = run("a", "list");

        assertThat(listed.output()).containsPattern("idp +identity +v1 +1 file +changed")
                                   .containsPattern("nw +data +v1 +1 file +changed")
                                   .containsPattern("lon +tre +v1 +3 files +changed");
    }

    @Test
    void allAppliesTheActionToAllTheProjectStacks() throws Exception {
        project("a");
        write(home("a").resolve("projects/idp/project.yaml"), "projectStack:\n  id: idp\n  role: identity\n");
        Files.createDirectories(home("a").resolve("projects/empty"));

        Result pushed = run("a", "push", "all", "v1");
        Result pulled = run("b", "pull", "all", "v1");
        Result deleted = run("b", "delete", "all", "v1");

        assertThat(pushed.status()).as(pushed.output()).isZero();
        assertThat(pulled.status()).as(pulled.output()).isZero();
        assertThat(home("b").resolve("projects/lon/secrets/tre.secret")).exists();
        assertThat(home("b").resolve("projects/idp/project.yaml")).exists();
        assertThat(home("b").resolve("projects/empty")).doesNotExist();
        assertThat(deleted.status()).as(deleted.output()).isZero();
        assertThat(stored()).isEmpty();
    }

    @Test
    void allKeepsGoingAfterAFailureAndFails() throws Exception {
        project("a");
        write(home("a").resolve("projects/idp/project.yaml"), "projectStack:\n  id: idp\n");
        run("a", "push", "lon", "v1");
        write(home("a").resolve("projects/lon/members.csv"), "u2,bob@emrys.health\n");

        Result result = run("a", "push", "all", "v1");

        assertThat(result.status()).isNotZero();
        assertThat(result.output()).contains("idp/v1: stored").contains("Failed to push: lon");
        assertThat(stored()).contains("idp/v1/project.yaml");
    }

    @Test
    void allIsEverythingForList() throws Exception {
        project("a");
        run("a", "push", "lon", "v1");

        assertThat(run("a", "list", "all").output()).containsPattern("lon +tre +v1");
    }

    /** A tofu state, of a lineage and a serial. */
    private static String state(String lineage, int serial) {
        return "{\"lineage\": \"" + lineage + "\", \"serial\": " + serial + "}\n";
    }

    /** The config and cdktf of the project stack lon, as configure and a deploy leave them, with paths in the afon home. */
    private void deployed(String home, int serial) throws IOException {
        Path afonHome = home(home);
        write(afonHome.resolve("config-lon/afon.properties"), "KEYCLOAK_KUBECONFIG=" + afonHome + "/cdktf-idp/kube/aws-keycloak.config\n");
        write(afonHome.resolve("config-lon/project.yaml"), "projectStack:\n  id: lon\n");
        write(afonHome.resolve("cdktf-lon/terraform.aws-full.tfstate"), state("l1", serial));
        write(afonHome.resolve("cdktf-lon/stacks/aws-full/cdk.tf.json"), "{\"path\": \"" + afonHome + "/cdktf-lon/terraform.aws-full.tfstate\"}\n");
        write(afonHome.resolve("cdktf-lon/stacks/aws-full/.terraform/provider"), "big\n");
        write(afonHome.resolve("cdktf-lon/kube/aws-full.config"), "local\n");
        write(afonHome.resolve("logs/lon.last-run"), "status=0\n");
    }

    @Test
    void theConfigAndStateAreStoredAndPulledWithThePathsOfTheAfonHomeItIsPulledTo() throws Exception {
        project("a");
        deployed("a", 1);
        run("a", "push", "lon", "v1");

        assertThat(stored()).containsExactly("lon/v1/cdktf/stacks/aws-full/cdk.tf.json", "lon/v1/cdktf/terraform.aws-full.tfstate",
                                             "lon/v1/config/afon.properties", "lon/v1/config/project.yaml", "lon/v1/last-run", "lon/v1/members.csv",
                                             "lon/v1/project.yaml", "lon/v1/secrets/tre.secret");
        assertThat(Files.readString(store.resolve(BUCKET + "/lon/v1/config/afon.properties"))).startsWith("KEYCLOAK_KUBECONFIG=@AFON_HOME@/cdktf-idp/");

        Result result = run("b", "pull", "lon", "v1");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(Files.readString(home("b").resolve("config-lon/afon.properties"))).startsWith("KEYCLOAK_KUBECONFIG=" + home("b") + "/cdktf-idp/");
        assertThat(Files.readString(home("b").resolve("cdktf-lon/stacks/aws-full/cdk.tf.json"))).contains(home("b") + "/cdktf-lon/");
        assertThat(home("b").resolve("logs/lon.last-run")).exists();
        assertThat(run("b", "pull", "lon", "v1").output()).contains("up to date");
        assertThat(run("b", "push", "lon", "v1").output()).contains("lon/v1: up to date");
    }

    @Test
    void newerStateReplacesOlderAndIsNotReplacedByItWithoutForce() throws Exception {
        project("a");
        deployed("a", 1);
        run("a", "push", "lon", "v1");
        run("b", "pull", "lon", "v1");
        deployed("a", 2);

        Result newer = run("a", "push", "lon", "v1");
        Result older = run("b", "push", "lon", "v1");
        Result pulled = run("b", "pull", "lon", "v1");

        assertThat(newer.status()).as(newer.output()).isZero();
        assertThat(older.status()).isNotZero();
        assertThat(older.output()).contains("is newer than lon here");
        assertThat(pulled.status()).as(pulled.output()).isZero();
        assertThat(Files.readString(home("b").resolve("cdktf-lon/terraform.aws-full.tfstate"))).isEqualTo(state("l1", 2));
        deployed("a", 1);
        Result behind = run("a", "pull", "lon", "v1", "--dry-run");
        assertThat(behind.status()).as(behind.output()).isZero();
        deployed("b", 3);
        Result ahead = run("b", "pull", "lon", "v1");
        assertThat(ahead.status()).isNotZero();
        assertThat(ahead.output()).contains("here is newer than lon/v1");
    }

    @Test
    void aStateThatWasTakenDownIsRemovedFromTheSnapshotAndWhereItIsPulled() throws Exception {
        project("a");
        deployed("a", 1);
        run("a", "push", "lon", "v1");
        run("b", "pull", "lon", "v1");
        Path state = home("a").resolve("cdktf-lon/terraform.aws-full.tfstate");
        Files.move(state, state.resolveSibling("terraform.aws-full.tfstate.backup"));

        Result pushed = run("a", "push", "lon", "v1");
        Result stale = run("b", "push", "lon", "v1");
        Result pulled = run("b", "pull", "lon", "v1");

        assertThat(pushed.status()).as(pushed.output()).isZero();
        assertThat(stored()).contains("lon/v1/cdktf/terraform.aws-full.tfstate.deleted").doesNotContain("lon/v1/cdktf/terraform.aws-full.tfstate");
        assertThat(stale.status()).as(stale.output()).isNotZero();
        assertThat(pulled.status()).as(pulled.output()).isZero();
        assertThat(home("b").resolve("cdktf-lon/terraform.aws-full.tfstate")).doesNotExist();
        assertThat(home("b").resolve("cdktf-lon/terraform.aws-full.tfstate.backup")).exists();

        // deployed again, which is a state of a new lineage
        write(state, state("l2", 1));
        Result again = run("a", "push", "lon", "v1");

        assertThat(again.status()).as(again.output()).isZero();
        assertThat(stored()).contains("lon/v1/cdktf/terraform.aws-full.tfstate").doesNotContain("lon/v1/cdktf/terraform.aws-full.tfstate.deleted");
    }

    /** The TRE project stack cvd, which needs the identity idp, and the Data Providers lon, which also needs idp, and away, which is not here. */
    private void tre(String home) throws IOException {
        write(home(home).resolve("projects/cvd/project.yaml"), """
            projectStack:
              id: cvd
            identity:
              projectStack: idp  # the central one
            dataProviders:
              named:
                - projectStack: lon
                  catalogs: [cvd]
                - {projectStack: away, catalogs: [cvd]}
            """);
        write(home(home).resolve("projects/idp/project.yaml"), "projectStack:\n  id: idp\n  role: identity\n");
        write(home(home).resolve("projects/lon/project.yaml"), "projectStack:\n  id: lon\nidentity:\n  projectStack: idp\n");
    }

    @Test
    void withNeedsTakesTheProjectStacksThatItNeeds() throws Exception {
        tre("a");

        Result alone = run("a", "push", "cvd", "v1");
        Result pushed = run("a", "push", "cvd", "v1", "--with-needs");
        Result pulled = run("b", "pull", "cvd", "v1", "--with-needs");

        assertThat(alone.output()).doesNotContain("idp");
        assertThat(pushed.status()).as(pushed.output()).isZero();
        assertThat(pushed.output()).contains("away: left out");
        assertThat(stored()).containsExactly("cvd/v1/project.yaml", "idp/v1/project.yaml", "lon/v1/project.yaml");
        assertThat(pulled.status()).as(pulled.output()).isZero();
        assertThat(pulled.output()).contains("away: left out");
        assertThat(home("b").resolve("projects/idp/project.yaml")).exists();
        assertThat(home("b").resolve("projects/lon/project.yaml")).exists();
    }

    @Test
    void withNeedsKeepsANeededProjectStackThatIsNewerInTheStore() throws Exception {
        tre("a");
        write(home("a").resolve("cdktf-idp/terraform.aws-keycloak.tfstate"), state("l1", 1));
        run("a", "push", "cvd", "v1", "--with-needs");
        run("b", "pull", "cvd", "v1", "--with-needs");
        write(home("a").resolve("cdktf-idp/terraform.aws-keycloak.tfstate"), state("l1", 2));
        run("a", "push", "idp", "v1");

        Result result = run("b", "push", "cvd", "v1", "--with-needs");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(result.output()).contains("idp/v1: kept");
        assertThat(Files.readString(store.resolve(BUCKET + "/idp/v1/cdktf/terraform.aws-keycloak.tfstate"))).isEqualTo(state("l1", 2));
    }

    @Test
    void pushInTheHomeOfAProjectStackStoresItsConfigAndState() throws Exception {
        project("a");
        deployed("a", 1);
        Path afonHome = home("a");
        Path projectHome = Files.createDirectories(afonHome.resolve("projects/lon/home"));
        Files.deleteIfExists(projectHome.resolve("config"));
        Files.createSymbolicLink(projectHome.resolve("config"), afonHome.resolve("config-lon"));
        Files.createSymbolicLink(projectHome.resolve("cdktf"), afonHome.resolve("cdktf-lon"));
        Files.createSymbolicLink(projectHome.resolve("projects"), afonHome.resolve("projects"));

        Result result = run("a/projects/lon/home", "push", "lon", "v1");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(stored()).contains("lon/v1/config/afon.properties", "lon/v1/project.yaml")
            .anyMatch(name -> name.startsWith("lon/v1/cdktf/terraform."));
    }

    @Test
    void unlessNewerReplacesWhatCannotBeToldApartButNotWhatIsNewer() throws Exception {
        project("a");
        deployed("a", 1);
        run("a", "push", "lon", "v1");
        write(home("a").resolve("projects/lon/members.csv"), "u2,bob@emrys.health\n");
        assertThat(run("a", "push", "lon", "v1").status()).isNotZero();

        Result same = run("a", "push", "lon", "v1", "--unless-newer");

        assertThat(same.status()).as(same.output()).isZero();
        project("b");
        deployed("b", 2);
        run("b", "push", "lon", "v1", "--force");
        Result older = run("a", "push", "lon", "v1", "--unless-newer");
        assertThat(older.status()).as(older.output()).isNotZero();
        assertThat(older.output()).contains("is newer than lon here");
    }

    @Test
    void aPulledProjectStackLooksChangedSinceItWasConfiguredOnlyIfItWasWhereItWasPushed() throws Exception {
        project("a");
        deployed("a", 1);
        Path file = home("a").resolve("projects/lon/project.yaml");
        Path copy = home("a").resolve("config-lon/project.yaml");
        write(copy, Files.readString(file));
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() - 60_000));
        run("a", "push", "lon", "v1");

        run("b", "pull", "lon", "v1");

        assertThat(changedSinceConfigure("b")).isFalse();

        Files.setLastModifiedTime(copy, FileTime.fromMillis(System.currentTimeMillis() - 120_000));
        run("a", "push", "lon", "v1");
        assertThat(stored()).contains("lon/v1/config-stale");
        run("b", "pull", "lon", "v1");
        assertThat(changedSinceConfigure("b")).isTrue();

        Files.setLastModifiedTime(copy, FileTime.fromMillis(System.currentTimeMillis()));
        run("a", "push", "lon", "v1");
        assertThat(stored()).doesNotContain("lon/v1/config-stale");
        Result result = run("b", "pull", "lon", "v1");
        assertThat(result.status()).as(result.output()).isZero();
        assertThat(changedSinceConfigure("b")).isFalse();
    }

    private boolean changedSinceConfigure(String home) throws IOException {
        return Files.getLastModifiedTime(home(home).resolve("projects/lon/project.yaml"))
                    .compareTo(Files.getLastModifiedTime(home(home).resolve("config-lon/project.yaml"))) > 0;
    }

    @Test
    void withKubeconfigsFetchesThoseOfTheClustersThatThePulledStatesHave() throws Exception {
        project("a");
        write(home("a").resolve("cdktf-lon/terraform.azure-polaris.tfstate"),
              "{\"lineage\": \"l\", \"serial\": 1, \"resources\": [{\"mode\": \"managed\", \"type\": \"azurerm_kubernetes_cluster\"}]}");
        write(home("a").resolve("cdktf-lon/terraform.azure-create.tfstate"),
              "{\"lineage\": \"c\", \"serial\": 1, \"resources\": [{\"mode\": \"managed\", \"type\": \"azurerm_storage_account\"}]}");
        run("a", "push", "lon", "v1");
        // a root with the scripts and a launcher that says what it is run with
        Path root = Files.createDirectories(dir.resolve("root"));
        Files.createSymbolicLink(root.resolve("scripts"), ROOT.resolve("scripts"));
        Path launcher = root.resolve("afon-cli.sh");
        write(launcher, "#!/usr/bin/env bash\necho \"LAUNCHED $* cloud=${AFON_CLOUD:-none}\"\n[ ! -f \"$0.fail\" ]\n");
        Files.setPosixFilePermissions(launcher, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE));

        Result result = run(root, "b", "pull", "lon", "v1", "--with-kubeconfigs");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(result.output().lines().filter(line -> line.startsWith("LAUNCHED")))
            .containsExactly("LAUNCHED --home " + home("b") + " manage-project-stack run lon azure-update-kube-config azure-polaris cloud=none");

        write(root.resolve("afon-cli.sh.fail"), "");
        Result failed = run(root, "b", "pull", "lon", "v1", "--with-kubeconfigs");
        assertThat(failed.status()).as(failed.output()).isZero();
        assertThat(failed.output()).contains("WARNING: Could not fetch the kubeconfig of azure-polaris of lon");
        assertThat(run("a", "push", "lon", "v1", "--with-kubeconfigs").status()).isNotZero();
    }

    @Test
    void pushNeedsAProjectYaml() throws Exception {
        Files.createDirectories(home("a").resolve("projects/lon"));

        Result result = run("a", "push", "lon", "v1");

        assertThat(result.status()).isNotZero();
        assertThat(result.output()).contains("No project.yaml");
    }

    @Test
    void refusesWhatIsNotAProjectStackIdOrIsMissing() throws Exception {
        assertThat(run("a", "push", "../lon", "v1").output()).contains("Invalid project stack id");
        assertThat(run("a", "push", "lon").output()).contains("Missing tag");
        assertThat(run("a", "push", "lon", "bad tag").status()).isNotZero();
    }
}
