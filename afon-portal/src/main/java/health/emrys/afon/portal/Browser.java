package health.emrys.afon.portal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * Opens a URL in the default browser of the machine, with the command that its OS has for it, as {@code java.awt.Desktop} needs a JVM that is not
 * headless.
 */
final class Browser {

    private Browser() {
    }

    static void open(String url) {
        List<String> command = command(System.getProperty("os.name"), url);
        try {
            new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {
            Logger logger = LoggerFactory.getLogger(Browser.class);
            // the link is on the console, to open by hand
            logger.warn("Could not open the browser with {}: {}", command.get(0), e.getMessage());
        }
    }

    static List<String> command(String os, String url) {
        String name = os.toLowerCase(Locale.ROOT);
        if (name.startsWith("mac")) {
            return List.of("open", url);
        }
        if (name.startsWith("windows")) {
            return List.of("rundll32", "url.dll,FileProtocolHandler", url);
        }
        return List.of("xdg-open", url);
    }
}
