package health.emrys.afon.ops;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
        List<String> command = new ArrayList<>(List.of("bash", ROOT.resolve("scripts/project/store.sh").toString()));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
        builder.environment().put("PATH", dir.resolve("bin") + ":" + System.getenv("PATH"));
        builder.environment().put("AFON_ROOT", ROOT.toString());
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
