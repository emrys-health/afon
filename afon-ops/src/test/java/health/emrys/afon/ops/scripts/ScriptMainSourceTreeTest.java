package health.emrys.afon.ops.scripts;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class ScriptMainSourceTreeTest {

    private static final Path ROOT = Path.of("..").toAbsolutePath().normalize();

    @Test
    void runsTheScriptsOfTheSourceTreeWithoutACliDistribution(@TempDir Path home) throws IOException, InterruptedException {
        Path script = Files.writeString(home.resolve("root.sh"), "echo \"root=$AFON_ROOT\"\n");
        ProcessBuilder builder = new ProcessBuilder(ScriptMain.afonCliScriptsSh(ROOT.toString(), null).getPath(), script.toString())
            .redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("AFON_"));
        builder.environment().put("AFON_HOME", home.toString());

        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertThat(process.waitFor()).as(output).isZero();
        assertThat(output).contains("root=" + ROOT);
    }
}
