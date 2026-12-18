package health.emrys.afon.cdk.configs;

import com.fasterxml.jackson.databind.ObjectMapper;
import health.emrys.afon.cdk.SynthesisSupport;
import health.emrys.afon.config.StackId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The hub and the gate admit by the member claim, not by a list of users. */
class JupyterHubAdmissionTest {

    private static final String[] STACKS = {"aws-full", "azure-full", "gcp-full"};

    private static String plan(String stack, Path dir, Map<String, String> overrides) throws Exception {
        Map<String, String> config = new HashMap<>(Map.of("GOOGLE_APPLICATION_CREDENTIALS", "{\"a\":\"b\"}"));
        config.putAll(overrides);
        return SynthesisSupport.synthesise(StackId.parse(stack), dir.resolve(stack), config);
    }

    /** The config of a project stack's TRE, with what its Gitea signs members in with. */
    private static Map<String, String> project(Map<String, String> more) {
        Map<String, String> config = new HashMap<>(Map.of("PROJECT_ID", "xyz-yyyy-nnnn", "OIDC_GIT_AUDIENCE", "xyz-yyyy-nnnn-git",
                                                          "OIDC_GIT_CLIENT_SECRET", "git-secret", "GITEA_ACCESS", "oidc"));
        config.putAll(more);
        return config;
    }

    private static String hubConfig(String plan) throws Exception {
        return new ObjectMapper().readTree(plan)
            .path("resource").path("kubernetes_config_map").path("jupyterhubConfigMap").path("data").path("jupyterhub_config.py").asText();
    }

    @Test
    void admitsTheMemberRoleOutsideAProject(@TempDir Path dir) throws Exception {
        for (String stack : STACKS) {
            String plan = plan(stack, dir, Map.of());

            assertThat(hubConfig(plan)).as(stack).contains("c.GenericOAuthenticator.claim_groups_key = 'afon_roles'",
                                                           "c.GenericOAuthenticator.allowed_groups = {'member'}")
                                       .doesNotContain("allowed_users");
            assertThat(plan).as(stack).contains("claim/afon_roles: member").doesNotContain("jupyter-git-ingress");
        }
    }

    @Test
    void givesTheMembersTheirGitTokensWhereGiteaIsNotServed(@TempDir Path dir) throws Exception {
        for (String stack : STACKS) {
            String plan = plan(stack, dir, project(Map.of("GITEA_ACCESS", "token")));

            // no route, certificate or record for Git, and the hub, with the admin of Gitea, makes the members' tokens
            assertThat(plan).as(stack).doesNotContain("jupyter-git-ingress", "from: https://git.")
                            .contains("gitea.adminPassword", "http://gitea-http:3000");
            assertThat(hubConfig(plan)).as(stack).contains("import afon_git", "afon_git.provision");
        }
    }

    @Test
    void givesTheMembersNoGitTokensWhereGiteaIsServedOrHasPasswords(@TempDir Path dir) throws Exception {
        for (String stack : STACKS) {
            assertThat(plan(stack, dir, project(Map.of()))).as(stack).doesNotContain("gitea.adminPassword");
            assertThat(plan(stack, dir, Map.of("GITEA_ACCESS", "password"))).as(stack).doesNotContain("gitea.adminPassword");
        }
    }

    @Test
    void admitsTheMembersOfTheProjectStackForItsTre(@TempDir Path dir) throws Exception {
        for (String stack : STACKS) {
            String plan = plan(stack, dir, project(Map.of()));

            assertThat(hubConfig(plan)).as(stack).contains("c.GenericOAuthenticator.claim_groups_key = 'project'",
                                                           "c.GenericOAuthenticator.allowed_groups = {'xyz-yyyy-nnnn'}");
            assertThat(plan).as(stack).contains("claim/project: xyz-yyyy-nnnn");
            // the gate serves Git too, at its subdomain of the Jupyter domain
            assertThat(plan).as(stack).contains("jupyter-git-ingress", "from: https://git.");
        }
    }

    @Test
    void requiresTheAudienceAndAcrOfAProjectStacksToken(@TempDir Path dir) throws Exception {
        for (String stack : STACKS) {
            String config = hubConfig(plan(stack, dir, project(Map.of("OIDC_AUDIENCE", "xyz-yyyy-nnnn-tre", "OIDC_ACR", "mfa"))));

            assertThat(config).as(stack).contains("_REQUIRED_AUDIENCE = 'xyz-yyyy-nnnn-tre'", "_REQUIRED_ACR = 'mfa'",
                                                  "c.GenericOAuthenticator.post_auth_hook = _require_project_token");
        }
    }

    @Test
    void requiresNothingMoreOutsideAProject(@TempDir Path dir) throws Exception {
        for (String stack : STACKS) {
            assertThat(hubConfig(plan(stack, dir, Map.of()))).as(stack).contains("_REQUIRED_AUDIENCE = ''", "_REQUIRED_ACR = ''");
        }
    }
}
