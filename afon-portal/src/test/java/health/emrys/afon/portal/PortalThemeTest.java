package health.emrys.afon.portal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class PortalThemeTest {

    @TempDir
    private Path home;

    @Test
    void isThatOfTheConfig() throws IOException {
        config("AFON_THEME=emrys-hdrs\n");

        assertThat(PortalTheme.of(home, null)).isEqualTo(new PortalTheme("emrys-hdrs", "Health Data Research Service"));
    }

    @Test
    void isThatAskedForOverThatOfTheConfig() throws IOException {
        config("AFON_THEME=emrys-hdrs\n");

        assertThat(PortalTheme.of(home, "emrys-afon").name()).isEqualTo("emrys-afon");
    }

    @Test
    void isTheDefaultIfTheConfigHasNoneOrABlankOne() throws IOException {
        assertThat(PortalTheme.of(home, null).name()).isEqualTo("emrys-afon");

        config("AFON_THEME=\n");

        assertThat(PortalTheme.of(home, " ").name()).isEqualTo("emrys-afon");
    }

    @Test
    void isTheDefaultForOneWithNoPortalPart() {
        assertThat(PortalTheme.of(home, "none").name()).isEqualTo("emrys-afon");
        assertThat(PortalTheme.of(home, "../emrys-hdrs").name()).isEqualTo("emrys-afon");
    }

    private void config(String properties) throws IOException {
        Files.createDirectories(home.resolve("config"));
        Files.writeString(home.resolve("config/afon.properties"), properties);
    }
}
