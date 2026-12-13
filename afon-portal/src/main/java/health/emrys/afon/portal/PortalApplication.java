package health.emrys.afon.portal;

import health.emrys.afon.config.ConfigUtils;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * The portal of the project stacks of the deployer: a web app, on the deployer's own machine, over the project stacks that are in
 * {@code <afon-home>/projects}.
 * <p>
 * Properties: {@code afon.portal.home}, the Afon home, else that of {@link ConfigUtils#afonHome()}; {@code afon.portal.cli}, the launcher that the
 * commands shown name, else {@code afon-cli.sh} in {@code AFON_CLI_DIR} or {@code <home>/cli}; {@code afon.portal.theme}, the theme, else {@code AFON_THEME} of the config, see {@link PortalTheme};
 * {@code afon.portal.open}, whether to open the sign in link in the default browser once started, as the {@code run} profile of the build does;
 * {@code afon.portal.token}, the token to sign in with, else one made at each launch.
 */
@SpringBootApplication
public class PortalApplication {

    public static void main(String[] args) {
        // before anything logs, as logback reads them when it starts
        if (System.getProperty(ConfigUtils.AFON_HOME_PROPERTY) == null) {
            System.setProperty(ConfigUtils.AFON_HOME_PROPERTY, ConfigUtils.afonHome());
        }
        if (System.getProperty("afon.logging.file") == null) {
            System.setProperty("afon.logging.file", "afon-portal.log");
        }
        SpringApplication.run(PortalApplication.class, args);
    }

    @Bean
    PortalSettings portalSettings(Environment environment) {
        Path home = Path.of(environment.getProperty("afon.portal.home", ConfigUtils.afonHome()));
        Path cli = Path.of(environment.getProperty("afon.portal.cli", cliDir(home, System.getenv("AFON_CLI_DIR")).resolve("afon-cli.sh").toString()));
        String token = environment.getProperty("afon.portal.token");
        return new PortalSettings(home, cli, token == null || token.isBlank() ? newToken() : token);
    }

    @Bean
    PortalTheme portalTheme(PortalSettings settings, Environment environment) {
        return PortalTheme.of(settings.home(), environment.getProperty("afon.portal.theme"));
    }

    /**
     * @return the dir of the launcher: {@code AFON_CLI_DIR} if set, as the launcher takes it, else {@code <home>/cli}
     */
    static Path cliDir(Path home, String afonCliDir) {
        return afonCliDir == null || afonCliDir.isBlank() ? home.resolve("cli") : Path.of(afonCliDir);
    }

    private static String newToken() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /**
     * Says where to sign in, on the console only, so that the token is not written to the log file.
     */
    @Bean
    Object signInAnnouncement(PortalSettings settings, Environment environment) {
        return new Object() {
            @EventListener(ApplicationReadyEvent.class)
            public void announce() {
                String link = String.format("http://127.0.0.1:%s/login?token=%s", environment.getProperty("local.server.port"), settings.token());
                System.out.printf("%nAfon portal: %s%n%n", link);
                if (environment.getProperty("afon.portal.open", Boolean.class, false)) {
                    Browser.open(link);
                }
            }
        };
    }
}
