package health.emrys.afon.portal;

import java.nio.file.Path;

/**
 * @param home  the Afon home whose project stacks the portal shows
 * @param cli   the launcher that runs the commands, {@code afon-cli.sh}
 * @param token what a browser signs in with
 */
record PortalSettings(Path home, Path cli, String token) {
}
