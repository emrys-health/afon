package health.emrys.afon.ops.project;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The deletion of the tokens of those who are not members, against a server that answers as Gitea's API does.
 */
class GiteaTokensTest {

    private static final String USERS = """
        [{"login": "root", "email": "root@example.org", "is_admin": true},
         {"login": "ada", "email": "Ada@example.org", "is_admin": false},
         {"login": "bob", "email": "bob@example.org", "is_admin": false}]""";

    private final List<String> deleted = new CopyOnWriteArrayList<>();
    private final List<String> authorisations = new CopyOnWriteArrayList<>();
    private volatile int deleteStatus = 204;
    private HttpServer server;
    private GiteaTokens tokens;

    @BeforeEach
    void gitea() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            authorisations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            String path = exchange.getRequestURI().getPath();
            boolean first = String.valueOf(exchange.getRequestURI().getQuery()).endsWith("page=1");
            if ("DELETE".equals(exchange.getRequestMethod())) {
                deleted.add(path);
                exchange.sendResponseHeaders(deleteStatus, -1);
            } else {
                String body = !first ? "[]" : path.endsWith("/admin/users") ? USERS : "[{\"id\": 7}, {\"id\": 9}]";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
            exchange.close();
        });
        server.start();
        tokens = new GiteaTokens(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "admin-token");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void deletesEveryTokenOfThoseWhoAreNotMembersAndNoneOfTheOthers() throws Exception {
        assertThat(tokens.deleteAllButThoseOf(List.of("ada@example.org"))).containsExactly("bob@example.org");

        // ada is a member, whatever the case of their email, and the admin keeps theirs
        assertThat(deleted).containsExactly("/api/v1/users/bob/tokens/7", "/api/v1/users/bob/tokens/9");
        assertThat(authorisations).containsOnly("Basic " + Base64.getEncoder().encodeToString("admin-token:".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void failsWhenGiteaDoesNotDeleteAToken() {
        deleteStatus = 401;
        assertThatThrownBy(() -> tokens.deleteAllButThoseOf(List.of())).isInstanceOf(IOException.class).hasMessageContaining("did not delete a token of ada");
    }
}
