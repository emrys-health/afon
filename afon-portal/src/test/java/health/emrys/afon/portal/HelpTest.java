package health.emrys.afon.portal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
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
    void runsTheLauncherForTheHelpOfAKnownCommand() throws IOException {
        Help.Output output = help().of("  afon-cli.sh   manage-project-stack  --help ");

        assertThat(output.command()).isEqualTo("afon-cli.sh manage-project-stack -h");
        assertThat(output.text()).isEqualTo("ran: --home " + home + " manage-project-stack -h\n");
        assertThat(help().of("-h").text()).isEqualTo("ran: --home " + home + " -h\n");
    }

    @Test
    void runsNothingElse() throws IOException {
        Help help = help();

        for (String line : List.of("", "afon-cli.sh", "afon-cli.sh db-smoke -h", "afon-cli.sh manage-project-stack", "manage-project-stack up lon -h",
                                   "--config-env x -h", "show-env; rm -rf / -h", "-h; ls")) {
            assertThatThrownBy(() -> help.of(line)).as(line).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void knowsTheCommandsThatAfonOpsHasHelpFor() throws IOException {
        Set<String> expected = new TreeSet<>(Set.of("manage-data", "manage-identity", "manage-project-stack"));
        try (Stream<Path> docs = Files.list(Path.of("../afon-ops/src/main/resources/help"))) {
            docs.map(doc -> doc.getFileName().toString()).filter(name -> name.endsWith(".md")).forEach(name -> expected.add(name.replace(".md", "")));
        }

        assertThat(Help.COMMANDS).containsExactlyElementsOf(expected);
    }
}
