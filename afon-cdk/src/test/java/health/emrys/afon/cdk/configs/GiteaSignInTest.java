package health.emrys.afon.cdk.configs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import health.emrys.afon.cdk.DockerImageResolver;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.AfonUser;
import health.emrys.afon.config.AfonUserProvider;
import health.emrys.afon.config.FilePropertyProvider;
import health.emrys.afon.config.MemberClaim;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Gitea in a project stack signs its members in with the central identity and takes no password; outside one it keeps the users of {@code users.csv}.
 */
class GiteaSignInTest {

    private final AfonPropertyProvider properties = new FilePropertyProvider("../templates/config");

    private GiteaConfig config() {
        if (properties.getValue(AfonProperty.GITEA_ACCESS, "").isBlank()) {
            properties.setValue(AfonProperty.GITEA_ACCESS, "password");
        }
        properties.setValue(AfonProperty.GITEA_ADMIN_PASSWORD, "adm1n-passw0rd");
        properties.setValue(AfonProperty.AWS_GITEA_BUCKET, "bucket");
        AfonUserProvider users = mock(AfonUserProvider.class);
        when(users.getAdmins()).thenReturn(List.of(AfonUserProvider.createUser("mauro", "12345678")));
        return new GiteaConfig(properties, users, AfonCloud.AWS, "full-x-cluster", DockerImageResolver.asDefined());
    }

    private GiteaConfig projectConfig() {
        properties.setValue(AfonProperty.PROJECT_ID, "xyz-yyyy-nnnn");
        properties.setValue(AfonProperty.GITEA_ACCESS, "oidc");
        properties.setValue(AfonProperty.OIDC_GIT_AUDIENCE, "xyz-yyyy-nnnn-git");
        properties.setValue(AfonProperty.OIDC_GIT_CLIENT_SECRET, "git-secret");
        properties.setValue(AfonProperty.OIDC_ISSUER_URL, "https://id.example.org/realms/polaris");
        properties.setValue(AfonProperty.AWS_JUPYTER_DOMAIN_NAME, "jupyter.example.org");
        properties.setValue(AfonProperty.AWS_OIDC_DOMAIN_NAME, "id.example.org");
        return config();
    }

    private static JsonNode values(GiteaConfig config) throws Exception {
        return new ObjectMapper().readTree(config.values(Optional.empty()));
    }

    @Test
    void outsideAProjectStackKeepsTheUsersOfUsersCsvAndTheirPasswords() throws Exception {
        GiteaConfig config = config();
        JsonNode gitea = values(config).path("gitea");

        assertThat(config.secretData().get("users")).startsWith("mauro,");
        assertThat(config.secretData()).doesNotContainKeys("key", "secret");
        assertThat(gitea.has("oauth")).isFalse();
        assertThat(gitea.path("config").has("service")).isFalse();
        assertThat(gitea.path("config").path("server").has("ROOT_URL")).isFalse();
    }

    @Test
    void withTokenAccessHasNeitherUsersNorSignInNorPasswordForm() throws Exception {
        properties.setValue(AfonProperty.GITEA_ACCESS, "token");
        GiteaConfig config = config();
        JsonNode gitea = values(config).path("gitea");

        assertThat(config.secretData()).containsEntry("users", "").doesNotContainKeys("key", "secret");
        assertThat(gitea.has("oauth")).isFalse();
        assertThat(gitea.path("config").path("service").path("ENABLE_PASSWORD_SIGNIN_FORM").asBoolean(true)).isFalse();
        // basic authentication stays, as the hub makes the members' tokens with the admin's password
        assertThat(gitea.path("config").path("service").has("ENABLE_BASIC_AUTHENTICATION")).isFalse();
        assertThat(gitea.path("config").path("repository").path("ENABLE_PUSH_CREATE_USER").asBoolean()).isTrue();
        assertThat(gitea.path("config").path("server").has("ROOT_URL")).isFalse();
    }

    @Test
    void aProjectStackWithTokenAccessNeedsNoGitClient() throws Exception {
        GiteaConfig config = projectConfig();
        properties.setValue(AfonProperty.GITEA_ACCESS, "token");
        properties.setValue(AfonProperty.OIDC_GIT_CLIENT_SECRET, "");

        assertThat(config.secretData()).containsEntry("users", "").doesNotContainKeys("key", "secret");
        assertThat(values(config).path("gitea").has("oauth")).isFalse();
    }

    @Test
    void inAProjectStackSignsInOnlyItsMembersThroughTheCentralIdentity() throws Exception {
        GiteaConfig config = projectConfig();
        JsonNode gitea = values(config).path("gitea");
        JsonNode oauth = gitea.path("oauth").get(0);

        assertThat(config.secretData()).containsEntry("key", "xyz-yyyy-nnnn-git").containsEntry("secret", "git-secret").containsEntry("users", "");
        assertThat(oauth.path("name").asText()).isEqualTo("keycloak");
        assertThat(oauth.path("autoDiscoverUrl").asText()).isEqualTo("https://id.example.org/realms/polaris/.well-known/openid-configuration");
        assertThat(oauth.path("requiredClaimName").asText()).isEqualTo("project");
        assertThat(oauth.path("requiredClaimValue").asText()).isEqualTo("xyz-yyyy-nnnn");
        assertThat(gitea.path("config").path("server").path("ROOT_URL").asText()).isEqualTo("https://git.jupyter.example.org/");
    }

    @Test
    void inAProjectStackTakesNoPasswordAndLinksNoAccount() throws Exception {
        JsonNode config = values(projectConfig()).path("gitea").path("config");

        assertThat(config.path("service").path("ENABLE_PASSWORD_SIGNIN_FORM").asBoolean(true)).isFalse();
        assertThat(config.path("service").path("ENABLE_BASIC_AUTHENTICATION").asBoolean(true)).isFalse();
        assertThat(config.path("oauth2_client").path("ACCOUNT_LINKING").asText()).isEqualTo("disabled");
        assertThat(config.path("oauth2_client").path("ENABLE_AUTO_REGISTRATION").asBoolean()).isTrue();
    }

    @Test
    void inAProjectStackRefusesToDeployWithoutTheSecretOfTheGitClient() {
        GiteaConfig config = projectConfig();
        properties.setValue(AfonProperty.OIDC_GIT_CLIENT_SECRET, "");

        assertThatThrownBy(config::secretData).isInstanceOf(IllegalStateException.class).hasMessageContaining("OIDC_GIT_CLIENT_SECRET");
    }

    @Test
    void theGateLetsOnlyMembersThroughToGit() {
        MemberClaim member = new MemberClaim("project", "xyz-yyyy-nnnn");
        String yaml = PomeriumConfig.configYaml(JupyterHubConfig.MFA_UPSTREAMS, "https://id.example.org/realms/polaris", "jupyter.example.org", "id", "secret",
                                                "shared", "cookie", member, Optional.empty(), Optional.of("git.jupyter.example.org"));
        Map<String, Object> root = new org.yaml.snakeyaml.Yaml().load(yaml);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> routes = (List<Map<String, Object>>) root.get("routes");

        assertThat(routes).filteredOn(route -> "https://git.jupyter.example.org".equals(route.get("from"))).singleElement()
            .satisfies(route -> {
                assertThat(route).containsEntry("to", "http://gitea-http:3000").containsKey("policy").doesNotContainKey("pass_identity_headers");
                assertThat(route.get("policy").toString()).contains("claim/project", "xyz-yyyy-nnnn");
            });
    }
}
