package health.emrys.afon.security.keycloak;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A member's sign-in to a project stack's Gitea, and the personal access token that they make there, against a server that answers as Gitea does.  The realm is
 * at another host than Gitea, as it is told apart by it.
 */
class KeyCloakGiteaTokenTest {

    private static final String TOKEN = "0123456789abcdef0123456789abcdef01234567";

    private HttpServer server;
    private URI git;
    private volatile String posted;
    private volatile boolean refused;

    @BeforeEach
    void gitea() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        git = URI.create("http://localhost:" + server.getAddress().getPort() + "/");
        server.createContext("/user/oauth2/keycloak", exchange -> {
            if (refused) {
                page(exchange, 403, "Sign-in is not allowed");
            } else {
                redirect(exchange, "/dashboard");
            }
        });
        server.createContext("/dashboard", exchange -> page(exchange, 200, "Dashboard"));
        server.createContext("/user/settings/applications", exchange -> {
            if ("POST".equals(exchange.getRequestMethod())) {
                posted = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Set-Cookie", "flash=token; Path=/");
                redirect(exchange, "/user/settings/applications");
            } else {
                boolean flashed = String.valueOf(exchange.getRequestHeaders().getFirst("Cookie")).contains("flash=token");
                page(exchange, 200, flashed ? "<div class=\"ui info message flash-message flash-info\"><p>" + TOKEN + "</p></div>" : "<form></form>");
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().add("Location", location);
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    private static void page(HttpExchange exchange, int status, String html) throws IOException {
        byte[] body = ("<html><body>" + html + "</body></html>").getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private KeyCloakMemberLogin login() {
        return new KeyCloakMemberLogin(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/realms/polaris"));
    }

    @Test
    void makesATokenThatMayWriteTheMembersRepositories() throws Exception {
        assertThat(login().giteaToken(git, "smoke-1", "ada@example.org", "password", "totp")).isEqualTo(TOKEN);
        assertThat(posted).contains("name=smoke-1", "scope-repository=write%3Arepository", "scope-user=write%3Auser");
    }

    @Test
    void saysThatGiteaRefusedTheMember() {
        refused = true;
        assertThatThrownBy(() -> login().giteaToken(git, "smoke-1", "ada@example.org", "password", "totp"))
            .isInstanceOf(KeyCloakMemberLogin.MemberLoginException.class).hasMessageContaining("Gitea refused ada@example.org");
    }
}
