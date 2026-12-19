package health.emrys.afon.portal;

import health.emrys.afon.project.ProjectStackRun;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PortalApplicationTest {

    private static final String COOKIE = "afon-portal=secret";

    @LocalServerPort
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();

    private static Path home;

    /**
     * An Afon home with an identity project stack that is up, a Data Provider that is down, and a file that is not valid.
     */
    @DynamicPropertySource
    static void home(DynamicPropertyRegistry registry) {
        try {
            home = Files.createTempDirectory("afon-portal");
            write(home.resolve("projects/idp/project.yaml"), """
                projectStack:
                  id: idp
                  role: identity
                  cloud: aws
                """);
            write(home.resolve("cdktf-idp/terraform.aws-keycloak.tfstate"), """
                {"resources": [{"mode": "managed", "type": "aws_eks_cluster", "name": "cluster", "instances": [{}]}]}
                """);
            write(home.resolve("projects/broken/project.yaml"), "projectStack: {}\n");
            registry.add("afon.portal.home", home::toString);
            registry.add("afon.portal.cli", () -> "/opt/afon/afon-cli.sh");
            registry.add("afon.portal.token", () -> "secret");
            registry.add("server.port", () -> "0");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    void servesTheDefaultThemeWithoutSigningIn() throws Exception {
        HttpResponse<String> css = send(request("/theme/css/theme.css"));
        assertThat(css.statusCode()).isEqualTo(200);
        assertThat(css.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(send(request("/index.html")).headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(css.body()).contains("--brand-primary: #167D7F");
        assertThat(send(request("/theme/images/favicon.ico")).statusCode()).isEqualTo(200);
        HttpResponse<String> root = send(request("/favicon.ico"));
        assertThat(root.statusCode()).isEqualTo(200);
        assertThat(root.headers().firstValue("Content-Type")).hasValueSatisfying(type -> assertThat(type).contains("icon"));
        assertThat(root.body()).isEqualTo(send(request("/theme/images/favicon.ico")).body());
        assertThat(root.headers().firstValue("Cache-Control")).hasValueSatisfying(control -> assertThat(control).contains("max-age").doesNotContain("no-store"));
        assertThat(send(request("/theme/css/theme.css")).headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(send(request("/api/theme").header("Cookie", COOKIE)).body()).contains("\"name\":\"emrys-afon\"", "\"displayName\":\"Afon\"");
    }

    @Test
    void apiNeedsTheCookie() throws Exception {
        assertThat(send(request("/api/project-stacks")).statusCode()).isEqualTo(401);
    }

    @Test
    void loginSwapsTheTokenForTheCookie() throws Exception {
        HttpResponse<String> refused = send(request("/login?token=wrong"));
        assertThat(refused.statusCode()).isEqualTo(401);
        assertThat(refused.body()).contains("open the link that it printed when it last started");
        HttpResponse<String> response = send(request("/login?token=secret"));
        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Set-Cookie").orElseThrow()).contains(COOKIE, "HttpOnly", "SameSite=Strict");
    }

    @Test
    void listsProjectStacksWithTheirStatusAndTheErrorOfAnInvalidOne() throws Exception {
        String body = get("/api/project-stacks").body();
        assertThat(body).contains("\"id\":\"idp\"", "\"role\":\"identity\"", "\"status\":\"up\"", "\"id\":\"broken\"", "\"status\":\"unknown\"");
    }

    @Test
    void listsTheStacksOfTheEnvsButNotThoseOfProjectStacks() throws Exception {
        write(home.resolve("cdktf-dev/terraform.aws-full.tfstate"), """
            {"resources": [{"mode": "managed", "type": "aws_eks_cluster", "name": "cluster", "instances": [{}]}]}
            """);
        write(home.resolve("cdktf-dev/terraform.aws-full.tfstate.backup"), "{}");
        write(home.resolve("cdktf-dev/terraform.gcp-full.tfstate.backup"), "{}");
        write(home.resolve("cdktf-dev/stacks/azure-full/cdk.tf.json"), "{}");
        Files.createDirectories(home.resolve("config-dev"));
        Files.createSymbolicLink(home.resolve("cdktf"), home.resolve("cdktf-dev"));

        String body = get("/api/stacks").body();

        String cli = "afon-cli.sh --home " + home + " --env dev manage-stack ";
        assertThat(body).contains("\"env\":\"dev\",\"id\":\"aws-full\",\"cloud\":\"aws\",\"status\":\"up\",\"current\":true",
                                  "\"id\":\"gcp-full\",\"cloud\":\"gcp\",\"status\":\"down\"",
                                  cli + "setup aws-full", cli + "deploy aws-full", cli + "delete aws-full")
                        .containsOnlyOnce("\"id\":\"aws-full\"")
                        .doesNotContain("azure-full", "aws-keycloak");
        assertThat(send(request("/api/stacks")).statusCode()).isEqualTo(401);
    }

    @Test
    void givesTheLastRunAndLogOfAStack() throws Exception {
        new ProjectStackRun("setup aws-lab", "2026-12-13T10:00:00", "2026-12-13T10:05:00", 1, "Failed at step deploy-stack: resume from it", 1)
            .write(home.resolve("cdktf-qa/aws-lab.last-run"));

        assertThat(get("/api/stacks").body()).contains("\"id\":\"aws-lab\"", "\"outcome\":\"failed\"", "manage-stack setup aws-lab deploy-stack");

        assertThat(get("/api/stacks/aws-lab/log").body()).contains("\"exists\":false");
        write(home.resolve("logs/aws-lab.log"), "a line\n");
        assertThat(get("/api/stacks/aws-lab/log").body()).contains("\"text\":\"a line\\n\"");
        assertThat(get("/api/stacks/idp/log").statusCode()).isEqualTo(400);
        assertThat(send(request("/api/stacks/aws-lab/log")).statusCode()).isEqualTo(401);
    }

    @Test
    void givesTheStagesCommandsAndFileOfAProjectStack() throws Exception {
        String body = get("/api/project-stacks/idp").body();
        assertThat(body).contains("\"stack\":\"aws-keycloak\",\"status\":\"up\"",
                                  "\"up\":\"afon-cli.sh --home " + home + " manage-project-stack up idp\"",
                                  "manage-project-stack down idp", "role: identity");
    }

    @Test
    void saysWhereTheDirsAreAndTheNamesInThem() throws Exception {
        assertThat(get("/api/dirs/cli").body()).contains("\"path\":\"/opt/afon\"", "\"exists\":false");
        assertThat(get("/api/dirs/projects").body()).contains("\"entries\":[\"broken/\",\"idp/\"]");
        assertThat(get("/api/dirs/stacks").body()).contains("cdktf/stacks\"");
        assertThat(get("/api/dirs/secrets").statusCode()).isEqualTo(404);
        assertThat(send(request("/api/dirs/config")).statusCode()).isEqualTo(401);
        assertThat(PortalApplication.cliDir(home, null)).isEqualTo(home.resolve("cli"));
        assertThat(PortalApplication.cliDir(home, "/opt/cli")).isEqualTo(Path.of("/opt/cli"));
    }

    @Test
    void namesTheFilesOfTheConfigOfTheEnvSwitchedToButNotWhatIsInThem() throws Exception {
        write(home.resolve("config-test/secret.properties"), "PASSWORD=hidden\n");
        Files.createSymbolicLink(home.resolve("config"), home.resolve("config-test"));

        assertThat(get("/api/dirs/config").body()).contains("\"target\":\"" + home.resolve("config-test").toRealPath(),
                                                           "\"entries\":[\"secret.properties\"]")
                                                  .doesNotContain("hidden");
    }

    @Test
    void givesTheEndOfTheLogOfAProjectStackWithItsColours() throws Exception {
        assertThat(get("/api/project-stacks/idp/log").body()).contains("\"exists\":false");

        write(home.resolve("logs/idp.log"), "first line\n" + "x".repeat(Logs.TAIL) + "\n\u001B[34mINFO\u001B[0;39m last line\n");

        assertThat(get("/api/project-stacks/idp/log").body()).contains("\"truncated\":true", "\"text\":\"\\u001B[34mINFO\\u001B[0;39m last line\\n\"")
                                                             .doesNotContain("first line");
        assertThat(get("/api/project-stacks/none/log").statusCode()).isEqualTo(404);
        assertThat(send(request("/api/project-stacks/idp/log")).statusCode()).isEqualTo(401);
    }

    @Test
    void warnsBeforeARunAndTellsTheLastOne() throws Exception {
        assertThat(get("/api/project-stacks/idp").body()).contains("it is not configured", "\"lastRun\":null");

        new ProjectStackRun("up idp", "2026-12-13T10:00:00", "2026-12-13T10:05:00", 1, "Stage identity failed", 1)
            .write(ProjectStackRun.file(home, "idp"));
        assertThat(get("/api/project-stacks").body()).contains("\"outcome\":\"failed\"", "Stage identity failed");

        new ProjectStackRun("down idp", "2026-12-13T11:00:00", null, null, null, ProcessHandle.current().pid()).write(ProjectStackRun.file(home, "idp"));
        assertThat(get("/api/project-stacks/idp").body()).contains("\"outcome\":\"running\"");

        new ProjectStackRun("down idp", "2026-12-13T11:00:00", null, null, null, Integer.MAX_VALUE).write(ProjectStackRun.file(home, "idp"));
        assertThat(get("/api/project-stacks/idp").body()).contains("\"outcome\":\"did not finish\"");
    }

    @Test
    void givesTheFileAsItReads() throws Exception {
        assertThat(get("/api/project-stacks/idp").body()).contains("\"content\":{\"projectStack\":{\"id\":\"idp\"");

        write(home.resolve("projects/bad/project.yaml"), "projectStack: [unclosed\n");
        assertThat(get("/api/project-stacks/bad").body()).contains("\"content\":null");
    }

    @Test
    void linksToTheServicesOfAProjectStack() throws Exception {
        write(home.resolve("projects/cvd/project.yaml"), """
            projectStack: {id: cvd, cloud: aws}
            identity: {issuerUrl: "https://idp.example.org/realms/polaris", acr: mfa}
            dataProviders:
              defined:
                - {id: lon, catalogUri: "https://lon.example.org/api/catalog", catalogName: cvd, audience: polaris, bucket: cvd-data}
            members: [alice@example.org]
            stacks:
              create: {auditBucket: cvd-audit}
            """);
        assertThat(get("/api/project-stacks/cvd").body()).contains("\"role\":\"tre\"", "\"links\":[]");
        assertThat(get("/api/project-stacks/idp").body()).contains("\"links\":[]");

        write(home.resolve("config-cvd/afon.properties"), "ENV_NAME=dev\nGITEA_ACCESS=oidc\n");
        write(home.resolve("config-cvd/afon-aws.properties"), "AWS_JUPYTER_DOMAIN_NAME=aws-jupyter.cvd.${ENV_NAME}.click\n");

        assertThat(get("/api/project-stacks/cvd").body()).contains("\"links\":[{\"label\":\"JupyterHub\",\"url\":\"https://aws-jupyter.cvd.dev.click\"},"
            + "{\"label\":\"Gitea\",\"url\":\"https://git.aws-jupyter.cvd.dev.click\"}]");

        // with any other access, Git is not served outside the cluster
        write(home.resolve("config-cvd/afon.properties"), "ENV_NAME=dev\nGITEA_ACCESS=token\n");
        assertThat(get("/api/project-stacks/cvd").body()).contains("JupyterHub").doesNotContain("Gitea\",\"url");
    }

    @Test
    void linksToTheKeycloakOfAnIdentity() throws Exception {
        write(home.resolve("config-idp/afon-aws.properties"), "AWS_OIDC_DOMAIN_NAME=aws-oidc.idp.example.org\n");
        write(home.resolve("config-idp/afon.properties"), "ENV_NAME=dev\n");

        assertThat(get("/api/project-stacks/idp").body()).contains("\"url\":\"https://aws-oidc.idp.example.org/admin/\"");
    }

    @Test
    void givesTheCommandToResumeAFailedRunWith() throws Exception {
        new ProjectStackRun("up idp", "2026-12-13T10:00:00", "2026-12-13T10:05:00", 1,
                            "Stage identity failed.  Resume with: manage-project-stack up idp --from identity:setup_keycloak; rm -rf /", 1)
            .write(ProjectStackRun.file(home, "idp"));

        String body = get("/api/project-stacks/idp").body();

        assertThat(body).contains("manage-project-stack up idp --from identity:setup_keycloak\"",
                                  "manage-project-stack configure idp");
    }

    @Test
    void givesTheFileOfAnInvalidProjectStack() throws Exception {
        assertThat(get("/api/project-stacks/broken").body()).contains("\"yaml\":\"projectStack: {}");
    }

    @Test
    void rejectsAnUnknownProjectStackAndWhatIsNotAnId() throws Exception {
        assertThat(get("/api/project-stacks/none").statusCode()).isEqualTo(404);
        assertThat(get("/api/project-stacks/Not_An_Id").statusCode()).isEqualTo(400);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return send(request(path).header("Cookie", COOKIE));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
