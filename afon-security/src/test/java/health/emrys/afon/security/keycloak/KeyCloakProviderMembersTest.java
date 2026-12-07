package health.emrys.afon.security.keycloak;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/** The members' group outside a project: the requests that make it, against a KeyCloak that answers as the real one does. */
class KeyCloakProviderMembersTest {

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private HttpServer keycloak;
    private KeyCloakProvider provider;

    @BeforeEach
    void startKeyCloak() throws IOException {
        keycloak = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        keycloak.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String path = exchange.getRequestURI().getPath();
            String call = exchange.getRequestMethod() + " " + path;
            requests.add(call);
            bodies.add(body);
            if (path.endsWith("/protocol/openid-connect/token")) {
                reply(exchange, 200, "{\"access_token\":\"the-token\"}");
            } else if (call.equals("GET /admin/realms/polaris/clients")) {
                reply(exchange, 200, "[{\"id\":\"uuid\"}]");
            } else if (call.equals("GET /admin/realms/polaris/groups")) {
                reply(exchange, 200, "[{\"id\":\"gid\",\"name\":\"afon-members\"}]");
            } else if (call.equals("GET /admin/realms/polaris/clients/uuid/roles/member")) {
                reply(exchange, 200, "{\"id\":\"rid\",\"name\":\"member\"}");
            } else if (call.startsWith("GET")) {
                reply(exchange, 200, "[]");
            } else {
                reply(exchange, call.startsWith("POST") ? 201 : 204, "");
            }
        });
        keycloak.start();
        provider = new KeyCloakProvider("http://localhost:" + keycloak.getAddress().getPort(), "admin", "admin");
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

    private List<String> bodiesOf(String call) {
        List<String> found = new ArrayList<>();
        for (int i = 0; i < requests.size(); i++) {
            if (requests.get(i).equals(call)) {
                found.add(bodies.get(i));
            }
        }
        return found;
    }

    @Test
    void makesTheClaimTheRoleAndTheGroup() {
        provider.ensureMembers("env-client");

        assertThat(bodiesOf("POST /admin/realms/polaris/clients/uuid/protocol-mappers/models"))
            .anySatisfy(body -> assertThat(body).contains("\"claim.name\":\"afon_roles\"", "\"id.token.claim\":\"true\""));
        assertThat(requests).contains("POST /admin/realms/polaris/groups/gid/role-mappings/clients/uuid");
    }
}
