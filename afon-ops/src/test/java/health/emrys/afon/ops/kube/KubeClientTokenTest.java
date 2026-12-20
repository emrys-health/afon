package health.emrys.afon.ops.kube;

import com.sun.net.httpserver.HttpServer;
import health.emrys.afon.config.FilePropertyProvider;
import io.kubernetes.client.openapi.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A {@link KubeClient} whose kube config gets its token from a command, as that of EKS does, against a stand-in for the API
 * server.
 */
class KubeClientTokenTest {

    @TempDir
    Path dir;

    /** The tokens of the port-forwards that the API server was asked for. */
    private final List<String> tokens = new ArrayList<>();

    /** A client of the server. */
    private KubeClient client(HttpServer server) throws IOException {
        // a command giving token-1, then token-2, etc
        Path command = dir.resolve("get-token.sh");
        Files.writeString(command, """
            #!/bin/sh
            echo x >> "%s"
            n=$(($(wc -l < "%s")))
            echo "{\\"apiVersion\\":\\"client.authentication.k8s.io/v1beta1\\",\\"kind\\":\\"ExecCredential\\",\\"status\\":{\\"token\\":\\"token-$n\\"}}"
            """.formatted(dir.resolve("calls"), dir.resolve("calls")));
        Files.setPosixFilePermissions(command, PosixFilePermissions.fromString("rwx------"));
        Path kubeConfig = dir.resolve("kubeconfig");
        Files.writeString(kubeConfig, """
            apiVersion: v1
            kind: Config
            current-context: c
            contexts:
              - name: c
                context: {cluster: c, user: u}
            clusters:
              - name: c
                cluster: {server: "http://localhost:%d"}
            users:
              - name: u
                user:
                  exec:
                    apiVersion: client.authentication.k8s.io/v1beta1
                    command: "%s"
            """.formatted(server.getAddress().getPort(), command));
        Files.writeString(dir.resolve("afon.properties"), "CLUSTER_NAME=c\n");
        return new KubeClient(new FilePropertyProvider(dir.toString(), List.of("afon")), kubeConfig.toString());
    }

    private HttpServer answering(int status) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            tokens.add(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        return server;
    }

    @Test
    void getsAnotherTokenOnceIfAPortForwardIsUnauthorized() throws Exception {
        HttpServer server = answering(401);
        try (KubeClient client = client(server)) {
            assertThatThrownBy(() -> client.portForward("default", "polaris", 8181))
                .isInstanceOf(ApiException.class).hasMessageContaining("401 Unauthorized");

            assertThat(tokens).hasSize(2).doesNotHaveDuplicates();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void keepsTheTokenIfAPortForwardFailsOtherwise() throws Exception {
        HttpServer server = answering(403);
        try (KubeClient client = client(server)) {
            assertThatThrownBy(() -> client.portForward("default", "polaris", 8181)).isInstanceOf(ApiException.class);

            assertThat(tokens).hasSize(1);
        } finally {
            server.stop(0);
        }
    }
}
