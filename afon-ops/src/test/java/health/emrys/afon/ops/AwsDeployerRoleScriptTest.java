package health.emrys.afon.ops;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code scripts/aws/deployer-role.sh} makes, shows and deletes the IAM role that the deployers share: run here by bash with an {@code aws} that records its
 * arguments and says what exists by the files that the test makes, so that nothing is sent to AWS.
 */
class AwsDeployerRoleScriptTest {

    private static final Path ROOT = Path.of("..").toAbsolutePath().normalize();
    private static final String ROLE_ARN = "arn:aws:iam::418295715997:role/afon-deployer";

    @TempDir
    Path dir;

    private Path calls;
    private Path state;
    private Path home;

    private record Result(int status, String output) {
    }

    @BeforeEach
    void stubAws() throws IOException {
        calls = dir.resolve("calls");
        state = Files.createDirectories(dir.resolve("state"));
        Path bin = Files.createDirectories(dir.resolve("bin"));
        Path aws = bin.resolve("aws");
        // what exists is a file of the state dir: role, group, group-policy
        Files.writeString(aws, "#!/usr/bin/env bash\n"
                               + "echo \"$*\" >> '" + calls + "'\n"
                               + "S='" + state + "'\n"
                               + "case \"$*\" in\n"
                               + "  'sts get-caller-identity'*) echo arn:aws:iam::" + account() + ":user/maurotalevi ;;\n"
                               + "  'iam get-role'*) [ -f \"$S/role\" ] || exit 1; echo arn:aws:iam::418295715997:root ;;\n"
                               + "  'iam get-group-policy'*) [ -f \"$S/group-policy\" ] || exit 1 ;;\n"
                               + "  'iam get-group --group-name afon-deployers --query'*) echo maurotalevi philliphenry ;;\n"
                               + "  'iam get-group'*) [ -f \"$S/group\" ] || exit 1 ;;\n"
                               + "  'iam list-attached-role-policies'*) echo arn:aws:iam::aws:policy/PowerUserAccess ;;\n"
                               + "esac\n");
        aws.toFile().setExecutable(true);
        home = Files.createDirectories(dir.resolve("afon-home/config"));
        Files.writeString(home.resolve("afon.properties"), "");
        Files.writeString(home.resolve("afon-aws.properties"), "AWS_ACCOUNT_ID=418295715997\nAWS_REGION=eu-west-2\n");
        for (String name : List.of("catalogs", "catalogs-aws")) {
            Files.writeString(home.resolve(name + ".properties"), "");
        }
    }

    private static String account() {
        return "418295715997";
    }

    private void exists(String... what) throws IOException {
        for (String one : what) {
            Files.writeString(state.resolve(one), "");
        }
    }

    private Result run(String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("bash", ROOT + "/scripts/aws/deployer-role.sh"));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
        builder.environment().put("PATH", dir.resolve("bin") + ":" + System.getenv("PATH"));
        builder.environment().put("AFON_ROOT", ROOT.toString());
        builder.environment().put("AFON_HOME", home.getParent().toString());
        Process process = builder.start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Result(process.waitFor(), out);
    }

    private List<String> calls() throws IOException {
        return Files.exists(calls) ? Files.readAllLines(calls) : List.of();
    }

    @Test
    void createsTheRoleWithItsPoliciesAndLetsTheGroupAssumeIt() throws Exception {
        Result result = run("create");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(calls()).anyMatch(c -> c.startsWith("iam create-role --role-name afon-deployer --assume-role-policy-document") && c.contains("arn:aws:iam::418295715997:root")
                                          && c.contains("--max-session-duration 43200"))
                           .contains("iam attach-role-policy --role-name afon-deployer --policy-arn arn:aws:iam::aws:policy/PowerUserAccess",
                                     "iam attach-role-policy --role-name afon-deployer --policy-arn arn:aws:iam::aws:policy/IAMFullAccess",
                                     "iam create-group --group-name afon-deployers")
                           .anyMatch(c -> c.startsWith("iam put-group-policy --group-name afon-deployers --policy-name assume-deployer-role") && c.contains(ROLE_ARN));
        assertThat(result.output()).contains("role_arn = " + ROLE_ARN, "[profile afon-deployer]", "assumed-role/afon-deployer");
    }

    @Test
    void attachesThePoliciesGivenInsteadOfTheDefaultOnes() throws Exception {
        Result result = run("create", "--policy-arn", "arn:aws:iam::123:policy/narrow", "--policy-arn", "arn:aws:iam::123:policy/other");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(calls()).contains("iam attach-role-policy --role-name afon-deployer --policy-arn arn:aws:iam::123:policy/narrow",
                                     "iam attach-role-policy --role-name afon-deployer --policy-arn arn:aws:iam::123:policy/other")
                           .noneMatch(c -> c.contains("PowerUserAccess") || c.contains("IAMFullAccess"));
    }

    @Test
    void isSafeToRepeatAndKeepsWhatExists() throws Exception {
        exists("role", "group");

        Result result = run("create");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(result.output()).contains("Role afon-deployer already exists, skipping its policies", "Group afon-deployers already exists");
        assertThat(calls()).noneMatch(c -> c.startsWith("iam create-role") || c.startsWith("iam attach-role-policy") || c.startsWith("iam create-group"))
                           .anyMatch(c -> c.startsWith("iam put-group-policy"));
    }

    @Test
    void takesTheNamesOfTheRoleAndTheGroupAndTheProfile() throws Exception {
        Result result = run("create", "team-deployer", "--group", "team", "--profile", "team");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(calls()).anyMatch(c -> c.startsWith("iam create-role --role-name team-deployer")).contains("iam create-group --group-name team")
                           .anyMatch(c -> c.startsWith("iam put-group-policy --group-name team") && c.contains("role/team-deployer"));
        assertThat(result.output()).contains("[profile team]", "role_arn = arn:aws:iam::418295715997:role/team-deployer");
    }

    @Test
    void showsTheRoleAndChangesNothing() throws Exception {
        exists("role", "group", "group-policy");

        Result result = run();

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(result.output()).contains("Role " + ROLE_ARN, "arn:aws:iam::418295715997:root", "PowerUserAccess", "maurotalevi", "philliphenry", "role_arn = " + ROLE_ARN);
        assertThat(calls()).noneMatch(c -> c.startsWith("iam create") || c.startsWith("iam put") || c.startsWith("iam delete") || c.startsWith("iam attach"));
    }

    @Test
    void showsHowToCreateARoleThatDoesNotExist() throws Exception {
        Result result = run("show");

        assertThat(result.status()).isZero();
        assertThat(result.output()).contains("Role afon-deployer does not exist", "afon-cli.sh aws-deployer-role create");
    }

    @Test
    void deletesTheRoleWithItsPoliciesAndThePolicyOfTheGroup() throws Exception {
        exists("role", "group", "group-policy");

        Result result = run("delete");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(calls()).contains("iam detach-role-policy --role-name afon-deployer --policy-arn arn:aws:iam::aws:policy/PowerUserAccess",
                                     "iam delete-role --role-name afon-deployer",
                                     "iam delete-group-policy --group-name afon-deployers --policy-name assume-deployer-role")
                           .noneMatch(c -> c.startsWith("iam delete-group "));
    }

    @Test
    void deletingWhatIsNotThereIsSkipped() throws Exception {
        Result result = run("delete");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(result.output()).contains("Role afon-deployer does not exist, skipping");
        assertThat(calls()).noneMatch(c -> c.startsWith("iam delete"));
    }

    @Test
    void refusesAnotherAccountAndUnknownOptions() throws Exception {
        Files.writeString(home.resolve("afon-aws.properties"), "AWS_ACCOUNT_ID=999999999999\n");
        Result other = run("create");
        assertThat(other.status()).isEqualTo(1);
        assertThat(other.output()).contains("Logged in to AWS account 418295715997, not AWS_ACCOUNT_ID 999999999999");
        assertThat(calls()).noneMatch(c -> c.startsWith("iam create"));

        Files.writeString(home.resolve("afon-aws.properties"), "AWS_ACCOUNT_ID=418295715997\n");
        assertThat(run("create", "--nope").status()).isEqualTo(1);
    }
}
