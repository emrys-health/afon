package health.emrys.afon.ops.project;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.ops.kube.ExecResult;
import health.emrys.afon.ops.kube.KubeClient;
import health.emrys.afon.ops.kube.tools.PortForwarder;
import io.kubernetes.client.openapi.ApiException;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Deletes the personal access tokens of the Gitea of a project stack's TRE, which do not expire, and work without a sign-in.
 *
 * <p>Gitea takes no password, so this is its admin with a token, made for the purpose in Gitea's pod and deleted after, sent as basic authentication, which is
 * what Gitea's API for tokens asks for.  Gitea is reached through a port-forward to its pod.
 */
public final class GiteaTokens {

    private static final String NAMESPACE  = "default";
    private static final String DEPLOYMENT = "gitea";
    private static final String CONTAINER  = "gitea";
    private static final int    HTTP_PORT  = 3000;
    private static final int    PAGE_SIZE  = 50;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(20)).build();
    private final URI    gitea;
    private final String authorisation;

    /**
     * @param gitea      where Gitea is called, eg {@code http://localhost:3000}
     * @param adminToken a token of an admin of Gitea
     */
    GiteaTokens(URI gitea, String adminToken) {
        this.gitea         = gitea;
        this.authorisation = "Basic " + Base64.getEncoder().encodeToString((adminToken + ":").getBytes(StandardCharsets.UTF_8));
    }

    /** What is done with Gitea's tokens. */
    @FunctionalInterface
    public interface Work {
        void with(GiteaTokens tokens) throws IOException, InterruptedException;
    }

    /**
     * Does the work on the Gitea of the cluster, with a token of its admin that is deleted when the work is done.
     *
     * @throws ApiException with code 404 if the cluster has no Gitea
     */
    public static void inCluster(KubeClient kube, AfonPropertyProvider properties, Work work) throws Exception {
        String pod   = kube.podForDeployment(NAMESPACE, DEPLOYMENT);
        String admin = properties.getValue(AfonProperty.GITEA_ADMIN_USERNAME);
        String name  = "afon-" + System.currentTimeMillis();
        ExecResult made = kube.exec(NAMESPACE, pod, CONTAINER, Duration.ofMinutes(1), "gitea", "admin", "user", "generate-access-token",
                                    "--username", admin, "--token-name", name, "--scopes", "read:admin,write:user", "--raw");
        if (!made.isSuccess()) {
            // its output is not shown, as it may have the token
            throw new IOException("Gitea did not make a token for its admin " + admin);
        }
        String token = made.stdout().lines().map(String::strip).filter(line -> line.matches("[0-9a-f]{40}")).reduce((first, last) -> last)
                           .orElseThrow(() -> new IOException("Gitea gave no token for its admin " + admin));
        try (PortForwarder forward = new PortForwarder(kube, NAMESPACE, pod, 0, HTTP_PORT)) {
            GiteaTokens tokens = new GiteaTokens(URI.create("http://localhost:" + forward.localPort()), token);
            try {
                work.with(tokens);
            } finally {
                tokens.delete(admin, name);
            }
        }
    }

    /**
     * Deletes all the tokens of everyone who is not a member, so that it can be run again after a failure, whoever was removed then.  Admins keep theirs.
     *
     * @param members the emails of all the members
     * @return the emails of those whose tokens were deleted
     */
    public List<String> deleteAllButThoseOf(Collection<String> members) throws IOException, InterruptedException {
        Set<String> wanted = members.stream().map(email -> email.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        List<String> deleted = new ArrayList<>();
        for (JsonNode user : users(u -> !u.path("is_admin").asBoolean() && !wanted.contains(u.path("email").asText().toLowerCase(Locale.ROOT)))) {
            String login = user.path("login").asText();
            List<String> ids = tokensOf(login).stream().map(token -> token.path("id").asText()).toList();
            for (String id : ids) {
                delete(login, id);
            }
            if (!ids.isEmpty()) {
                deleted.add(user.path("email").asText());
            }
        }
        return deleted;
    }

    /** Deletes the token of the user with the name, or the id, if they have it. */
    public void delete(String login, String token) throws IOException, InterruptedException {
        HttpResponse<String> response = send("DELETE", "/api/v1/users/" + encode(login) + "/tokens/" + encode(token));
        if (response.statusCode() != 204 && response.statusCode() != 404) {
            throw new IOException("Gitea did not delete a token of " + login + ": HTTP " + response.statusCode() + " " + response.body());
        }
    }

    /** @return the login of the user with the email */
    public String loginOf(String email) throws IOException, InterruptedException {
        return users(u -> u.path("email").asText().equalsIgnoreCase(email)).stream().map(u -> u.path("login").asText()).findFirst()
                                                                           .orElseThrow(() -> new IOException("Gitea has no user " + email));
    }

    private List<JsonNode> users(Predicate<JsonNode> which) throws IOException, InterruptedException {
        return all("/api/v1/admin/users").stream().filter(which).toList();
    }

    private List<JsonNode> tokensOf(String login) throws IOException, InterruptedException {
        return all("/api/v1/users/" + encode(login) + "/tokens");
    }

    /** All the pages of a list, up to the first that is empty, as Gitea may give fewer than were asked for. */
    private List<JsonNode> all(String path) throws IOException, InterruptedException {
        List<JsonNode> all = new ArrayList<>();
        for (int page = 1; ; page++) {
            HttpResponse<String> response = send("GET", path + "?limit=" + PAGE_SIZE + "&page=" + page);
            if (response.statusCode() != 200) {
                throw new IOException("Gitea answered " + path + " with HTTP " + response.statusCode() + " " + response.body());
            }
            JsonNode entries = MAPPER.readTree(response.body());
            if (entries.isEmpty()) {
                return all;
            }
            entries.forEach(all::add);
        }
    }

    private HttpResponse<String> send(String method, String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(gitea.resolve(path)).timeout(Duration.ofSeconds(30)).header("Authorization", authorisation)
                                         .method(method, HttpRequest.BodyPublishers.noBody()).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static String encode(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
