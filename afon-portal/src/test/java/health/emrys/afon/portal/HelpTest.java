package health.emrys.afon.portal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HelpTest {

    @TempDir
    Path home;

    private Help help() throws IOException {
        Path cli = home.resolve("afon-cli.sh");
        Files.writeString(cli, "#!/usr/bin/env bash\necho \"ran: $*\"\n");
        assertThat(cli.toFile().setExecutable(true)).isTrue();
        return new Help(new PortalSettings(home, cli, "token"));
    }

    @Test
    void runsTheLauncherForTheHelpOfACommandThatHasIt() throws IOException {
        Help.Output output = help().of("manage-project-stack");

        assertThat(output.command()).isEqualTo("afon-cli.sh manage-project-stack -h");
        assertThat(output.text()).isEqualTo("ran: --home " + home + " manage-project-stack -h\n");
        assertThat(help().of("").text()).isEqualTo("ran: --home " + home + " -h\n");
    }

    @Test
    void runsNothingElse() throws IOException {
        Help help = help();

        for (String command : List.of("db-smoke", "manage-project-stack up lon", "--config-env", "show-env; rm -rf /", "-h")) {
            assertThatThrownBy(() -> help.of(command)).as(command).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void offersHelpOnlyForCommandsThatTheCliHasHelpFor() throws IOException {
        Set<String> expected = new TreeSet<>();
        try (Stream<Path> docs = Files.list(Path.of("../afon-ops/src/main/resources/help"))) {
            docs.map(doc -> doc.getFileName().toString()).filter(name -> name.endsWith(".md")).forEach(name -> expected.add(name.replace(".md", "")));
        }
        String cli = Files.readString(Path.of("../afon-cli/src/main/java/health/emrys/afon/cli/AfonCliApplication.java"));
        Matcher sets = Pattern.compile("(?:COMMANDS|SCRIPTS)_PRINTING_HELP = Set\\.of\\(([^)]*)\\)").matcher(cli);
        int found = 0;
        while (sets.find()) {
            found++;
            Pattern.compile("\"([^\"]+)\"").matcher(sets.group(1)).results().forEach(name -> expected.add(name.group(1)));
        }

        assertThat(found).isEqualTo(2);
        // a subset, so that a command that the CLI gains does not have to be offered here
        assertThat(Help.COMMANDS).isNotEmpty().isSubsetOf(expected);
    }
}
