package health.emrys.afon.portal;

import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.FilePropertyProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * The theme of {@code afon-theme} that the portal is shown in: that asked for, else {@code AFON_THEME} of the config, else {@value #DEFAULT}, as
 * deployments choose theirs.  One that has no {@code portal} part is shown as {@value #DEFAULT}.
 *
 * @param name        the theme, whose {@code themes/<name>/portal} is served at {@code /theme}
 * @param displayName what its {@code realm.properties} calls it, else its name
 */
record PortalTheme(String name, String displayName) {

    static final String DEFAULT = "emrys-afon";
    /** A theme names a path on the classpath. */
    private static final Pattern NAME = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");

    static PortalTheme of(Path home, String asked) {
        String name = isSet(asked) ? asked.strip() : configured(home);
        if (!NAME.matcher(name).matches() || resource(name, "portal/css/theme.css") == null) {
            logger().warn("Theme '{}' has no portal part: using {}", name, DEFAULT);
            name = DEFAULT;
        }
        return new PortalTheme(name, displayName(name));
    }

    String location() {
        return "classpath:/themes/" + name + "/portal/";
    }

    private static String configured(Path home) {
        Path config = home.resolve("config");
        if (!Files.isRegularFile(config.resolve("afon.properties"))) {
            return DEFAULT;
        }
        try {
            // the afon properties only: the portal has no need of the secrets
            String theme = new FilePropertyProvider(config.toString(), List.of("afon")).getValue(AfonProperty.AFON_THEME, DEFAULT);
            return isSet(theme) ? theme.strip() : DEFAULT;
        } catch (IllegalStateException e) {
            // eg a property that refers to one of the secrets
            logger().warn("Cannot read the theme from {}: {}", config, e.getMessage());
            return DEFAULT;
        }
    }

    private static String displayName(String name) {
        try (InputStream realm = resource(name, "realm.properties")) {
            if (realm == null) {
                return name;
            }
            Properties properties = new Properties();
            properties.load(realm);
            String displayName = properties.getProperty("displayName");
            return isSet(displayName) ? displayName.strip() : name;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static InputStream resource(String theme, String file) {
        return PortalTheme.class.getResourceAsStream("/themes/" + theme + "/" + file);
    }

    private static boolean isSet(String value) {
        return value != null && !value.isBlank();
    }

    private static Logger logger() {
        return LoggerFactory.getLogger(PortalTheme.class);
    }
}
