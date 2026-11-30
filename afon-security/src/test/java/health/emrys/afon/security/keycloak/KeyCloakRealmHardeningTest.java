package health.emrys.afon.security.keycloak;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The {@code polaris} realm that {@link KeyCloakProvider#createRealm} provisions (and converges on
 * existing deployments) must carry brute-force protection and a password policy, as its login page
 * and token endpoint are deliberately left internet-reachable by the ingress.
 */
class KeyCloakRealmHardeningTest {

    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private HttpServer keycloak;

    @BeforeEach
    void startKeyCloak() throws IOException {
        keycloak = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        keycloak.createContext("/", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            reply(exchange, 201, "");
        });
        keycloak.start();
    }

    @AfterEach
    void stop() {
        keycloak.stop(0);
    }

    private static void reply(HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(code, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    private KeyCloakProvider provider() {
        return new KeyCloakProvider("http://localhost:" + keycloak.getAddress().getPort(), "admin", "admin");
    }

    @Test
    void enablesBruteForceProtectionAndAPasswordPolicyOnTheRealm() throws IOException {
        provider().createRealm("the-token", "polaris");

        String body = bodies.get(bodies.size() - 1);
        // brute-force protection and its tuning: without these the realm runs on KeyCloak's default
        // (detection off), so passwords and the 6-digit TOTP in the afon-mfa-cli direct grant can be
        // guessed without limit.
        assertThat(body).contains("\"bruteForceProtected\":true",
                                  "\"failureFactor\":",
                                  "\"waitIncrementSeconds\":",
                                  "\"maxFailureWaitSeconds\":",
                                  "\"maxDeltaTimeSeconds\":",
                                  "\"quickLoginCheckMilliSeconds\":",
                                  "\"minimumQuickLoginWaitSeconds\":");
        // and a password policy, so member-chosen passwords set through the invitation
        // UPDATE_PASSWORD action can't be a single character.
        assertThat(body).contains("\"passwordPolicy\":",
                                  "length(12)",
                                  "notUsername",
                                  "notEmail",
                                  "passwordHistory(3)");
    }

    @Test
    void stillCarriesTheExistingRealmSettingsSoExistingCallersAreUnaffected() throws IOException {
        provider().createRealm("the-token", "polaris");

        String body = bodies.get(bodies.size() - 1);
        // The previously-sent keys must still be written exactly as before, so an upsert on a
        // deployed realm converges only the newly-added hardening and nothing else.
        assertThat(body).contains("\"realm\":\"polaris\"",
                                  "\"enabled\":true",
                                  "\"accessTokenLifespan\":",
                                  "\"ssoSessionMaxLifespan\":",
                                  "\"ssoSessionIdleTimeout\":",
                                  "\"loginTheme\":");
    }
}
