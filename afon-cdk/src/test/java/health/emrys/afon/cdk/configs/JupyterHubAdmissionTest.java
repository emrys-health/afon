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
            assertThat(plan).as(stack).contains("claim/afon_roles: member");
        }
    }

    @Test
    void admitsTheMembersOfTheProjectStackForItsTre(@TempDir Path dir) throws Exception {
        for (String stack : STACKS) {
            String plan = plan(stack, dir, Map.of("PROJECT_ID", "xyz-yyyy-nnnn"));

            assertThat(hubConfig(plan)).as(stack).contains("c.GenericOAuthenticator.claim_groups_key = 'project'",
                                                           "c.GenericOAuthenticator.allowed_groups = {'xyz-yyyy-nnnn'}");
            assertThat(plan).as(stack).contains("claim/project: xyz-yyyy-nnnn");
        }
    }

    @Test
    void requiresTheAudienceAndAcrOfAProjectStacksToken(@TempDir Path dir) throws Exception {
        for (String stack : STACKS) {
            String config = hubConfig(plan(stack, dir, Map.of("PROJECT_ID", "xyz-yyyy-nnnn", "OIDC_AUDIENCE", "xyz-yyyy-nnnn-tre", "OIDC_ACR", "mfa")));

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
