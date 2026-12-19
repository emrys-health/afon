package health.emrys.afon.portal;

import java.nio.file.Path;

/**
 * How the commands that the deployer types name the launcher.
 */
final class Cli {

    private Cli() {
    }

    /**
     * @return the launcher without its dir, see {@code /api/dirs/cli}, with the Afon home only if it is not the one that the launcher takes by default
     */
    static String of(Path home) {
        String homeOption = home.equals(Path.of(System.getProperty("user.home"), ".afon")) ? "" : " --home " + quoted(home.toString());
        return "afon-cli.sh" + homeOption;
    }

    /**
     * @return the text as a shell takes it as one word
     */
    static String quoted(String text) {
        return text.matches("[A-Za-z0-9_./-]+") ? text : "'" + text.replace("'", "'\\''") + "'";
    }
}
