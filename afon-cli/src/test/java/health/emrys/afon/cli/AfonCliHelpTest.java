package health.emrys.afon.cli;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import health.emrys.afon.config.ConfigUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Asking for the help of a command must not run it: that no command is run by a request for help, unless running it only prints its help.
 */
class AfonCliHelpTest {

    /** Not the config of whoever runs the tests, which may keep its secrets in the secret store */
    @BeforeAll
    static void useAnEmptyHome(@TempDir Path home) {
        System.setProperty(ConfigUtils.AFON_HOME_PROPERTY, home.toString());
    }

    @AfterAll
    static void forgetTheEmptyHome() {
        System.clearProperty(ConfigUtils.AFON_HOME_PROPERTY);
    }

    /** The ways of asking for help, as the args after the command. */
    private static final List<List<String>> HELP = List.of(
        List.of("-h"), List.of("--help"), List.of("help"), List.of("-h", "x"), List.of("x", "-h"), List.of("--option", "value", "--help"));

    /** The tools through which a script could change, or look at, something outside of this machine. */
    private static final List<String> TOOLS = List.of(
        "aws", "az", "gcloud", "gh", "kubectl", "helm", "tofu", "terraform", "docker", "psql", "curl", "wget", "snow", "uv", "cosign", "crane", "ssh", "scp",
        "java", "mvn", "git", "nc", "dig", "nslookup", "openssl", "keytool", "python", "python3", "pip", "jupyter");

    private final OpsCommands opsCommands = new OpsCommands();

    private record Invocation(String command, List<String> args) {
    }

    private PrintStream out;
    private PrintStream err;

    /** The help and the logs of the commands, which are kept off the console. */
    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();

    @BeforeEach
    void captureConsole() {
        out = System.out;
        err = System.err;
        PrintStream captured = new PrintStream(printed, true, StandardCharsets.UTF_8);
        System.setOut(captured);
        System.setErr(captured);
    }

    @AfterEach
    void restoreConsole() {
        System.setOut(out);
        System.setErr(err);
    }

    private List<Invocation> dispatch(List<String> args) {
        List<Invocation> invocations = new ArrayList<>();
        AfonCliApplication.dispatch(opsCommands, args.toArray(String[]::new),
                                    (target, commandArgs) -> invocations.add(new Invocation(OpsCommands.nameOf(target), List.of(commandArgs))));
        return invocations;
    }

    private static List<String> line(String command, List<String> args) {
        return Stream.concat(Stream.of(command), args.stream()).toList();
    }

    @Test
    void noCommandIsRunByAskingForHelpUnlessItOnlyPrintsIt() {
        assertThat(opsCommands.names()).contains("db-smoke", "delete-clients", "generate-all-documents", "key-cloak-smoke", "aws-destroy", "tofu-apply");

        for (String command : opsCommands.names()) {
            for (List<String> help : HELP) {
                List<String> line = line(command, help);
                for (Invocation invocation : dispatch(line)) {
                    if (AfonCliApplication.SCRIPTS_PRINTING_HELP.contains(command)) {
                        assertThat(invocation).as("%s", line).isEqualTo(new Invocation(command, List.of("-h")));
                    } else {
                        assertThat(AfonCliApplication.COMMANDS_PRINTING_HELP).as("%s", line).contains(invocation.command());
                        assertThat(invocation.args()).as("%s", line).containsAnyOf("-h", "--help");
                    }
                }
            }
        }
    }

    @Test
    void aCommandNamedByItsClassIsNotRunEither() {
        assertThat(dispatch(List.of("DbSmokeMain", "-h"))).isEmpty();
    }

    @Test
    void aCommandIsRunWhenHelpIsNotAskedFor() {
        assertThat(dispatch(List.of("db-smoke"))).containsExactly(new Invocation("db-smoke", List.of()));
        assertThat(dispatch(List.of("delete-clients", "x", "help"))).containsExactly(new Invocation("delete-clients", List.of("x", "help")));
        List<String> inAPod = List.of("pod", "--", "ls", "-h");
        assertThat(dispatch(line("kube-exec", inAPod))).containsExactly(new Invocation("kube-exec", inAPod));
    }

    @Test
    void helpIsForwardedToTheCommandsThatPrintTheirOwn() {
        assertThat(dispatch(List.of("manage-project-stack", "help"))).containsExactly(new Invocation("manage-project-stack", List.of("-h")));
        assertThat(dispatch(List.of("manage-stack", "compare", "--help")))
            .containsExactly(new Invocation("manage-stack", List.of("compare", "--help")));
        assertThat(dispatch(List.of("manage-stack", "-h"))).as("it has docs").isEmpty();
    }

    @Test
    void theCommandsSaidToPrintHelpExist() {
        assertThat(opsCommands.names()).containsAll(AfonCliApplication.COMMANDS_PRINTING_HELP).containsAll(AfonCliApplication.SCRIPTS_PRINTING_HELP);
    }

    static Stream<String> commandsPrintingHelp() {
        return AfonCliApplication.COMMANDS_PRINTING_HELP.stream().sorted();
    }

    @ParameterizedTest
    @MethodSource("commandsPrintingHelp")
    void theCommandPrintsItsUsage(String command) throws Exception {
        // a usage error would exit the JVM, failing the tests
        opsCommands.resolve(command).getMethod("main", String[].class).invoke(null, (Object) new String[]{"-h"});
        assertThat(printed.toString(StandardCharsets.UTF_8)).contains(command);
    }

    static Stream<String> scriptsPrintingHelp() {
        return AfonCliApplication.SCRIPTS_PRINTING_HELP.stream().sorted();
    }

    /**
     * Runs the script of the command as the cli does, with no env, and in place of each tool that reaches outside of this machine one that records that it
     * was called.
     */
    @ParameterizedTest
    @MethodSource("scriptsPrintingHelp")
    void theScriptOnlyPrintsItsHelp(String command, @TempDir Path dir) throws IOException, InterruptedException {
        Path calls = dir.resolve("calls");
        Path tools = Files.createDirectory(dir.resolve("tools"));
        for (String tool : TOOLS) {
            Path stub = Files.writeString(tools.resolve(tool), "#!/bin/bash\necho \"" + tool + " $*\" >> '" + calls + "'\nexit 1\n");
            assertThat(stub.toFile().setExecutable(true)).isTrue();
        }
        Path home = Files.createDirectory(dir.resolve("home"));
        // some scripts read the config before their args
        Path config = Files.createDirectory(home.resolve("config"));
        for (String name : List.of("afon", "catalogs", "secret", "afon-azure", "catalogs-azure")) {
            Files.createFile(config.resolve(name + ".properties"));
        }
        List<Path> before = filesIn(home);
        Path output = dir.resolve("output");

        Path script = Path.of("src/main/scripts/afon-cli-scripts.sh").toAbsolutePath();
        ProcessBuilder builder = new ProcessBuilder("/bin/bash", script.toString(), "--home", home.toString(), command, "-h")
            .directory(dir.toFile()).redirectErrorStream(true).redirectOutput(output.toFile());
        builder.environment().clear();
        builder.environment().put("PATH", tools + ":/usr/bin:/bin");
        builder.environment().put("HOME", home.toString());
        Process process = builder.start();
        process.getOutputStream().close();
        boolean exited = process.waitFor(30, TimeUnit.SECONDS);
        if (!exited) {
            process.destroyForcibly();
        }

        assertThat(exited).as("the script exited").isTrue();
        String printed = Files.readString(output);
        assertThat(process.exitValue()).as(printed).isZero();
        assertThat(printed).isNotBlank();
        assertThat(calls).as(() -> "called: " + read(calls)).doesNotExist();
        assertThat(filesIn(home)).containsExactlyElementsOf(before);
    }

    private static List<Path> filesIn(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.sorted().toList();
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            return Arrays.toString(e.getStackTrace());
        }
    }

}
