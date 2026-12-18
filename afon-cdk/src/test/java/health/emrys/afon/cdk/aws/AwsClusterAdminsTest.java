package health.emrys.afon.cdk.aws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import health.emrys.afon.cdk.SynthesisSupport;
import health.emrys.afon.config.StackId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** {@code AWS_CLUSTER_ADMINS} gives each principal an EKS access entry with the cluster admin policy. */
class AwsClusterAdminsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SSO = "arn:aws:iam::123456789012:role/aws-reserved/sso.amazonaws.com/AWSReservedSSO_Admin_1234";
    private static final String USER = "arn:aws:iam::123456789012:user/philliphenry";

    @Test
    void anAccessEntryDropsThePathOfARoleAndKeepsAUser() {
        assertThat(AwsCloudProvider.accessEntryPrincipal(SSO)).isEqualTo("arn:aws:iam::123456789012:role/AWSReservedSSO_Admin_1234");
        assertThat(AwsCloudProvider.accessEntryPrincipal("arn:aws:iam::123456789012:role/Deployers")).isEqualTo("arn:aws:iam::123456789012:role/Deployers");
        assertThat(AwsCloudProvider.accessEntryPrincipal(USER)).isEqualTo(USER);
    }

    @Test
    void refusesWhatIsNotAUserOrRoleSuchAsAGroup() {
        assertThatThrownBy(() -> AwsCloudProvider.accessEntryPrincipal("arn:aws:iam::123456789012:group/platform"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not the ARN of an IAM user or role").hasMessageContaining("do not take IAM groups");
        assertThatThrownBy(() -> AwsCloudProvider.accessEntryPrincipal("philliphenry")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theStackGivesEachPrincipalAnEntryAndTheClusterAdminPolicy(@TempDir Path dir) throws Exception {
        JsonNode plan = JSON.readTree(SynthesisSupport.synthesise(StackId.parse("aws-full"), dir, Map.of("AWS_CLUSTER_ADMINS", SSO + ", " + USER + ", " + SSO)));

        List<String> entries = principals(plan, "aws_eks_access_entry");
        assertThat(entries).hasSize(3).contains("arn:aws:iam::123456789012:role/AWSReservedSSO_Admin_1234", USER).anyMatch(arn -> arn.endsWith(":root"));
        assertThat(principals(plan, "aws_eks_access_policy_association")).containsExactlyInAnyOrderElementsOf(entries);
        for (var association : plan.path("resource").path("aws_eks_access_policy_association").properties()) {
            assertThat(association.getValue().path("policy_arn").asText()).isEqualTo("arn:aws:eks::aws:cluster-access-policy/AmazonEKSClusterAdminPolicy");
            assertThat(association.getValue().path("access_scope").path("type").asText()).isEqualTo("cluster");
        }
    }

    @Test
    void withoutThePropertyOnlyTheRootUserHasAnEntry(@TempDir Path dir) throws Exception {
        JsonNode plan = JSON.readTree(SynthesisSupport.synthesise(StackId.parse("aws-full"), dir, Map.of()));

        assertThat(principals(plan, "aws_eks_access_entry")).singleElement().asString().endsWith(":root");
    }

    private static List<String> principals(JsonNode plan, String type) {
        List<String> principals = new ArrayList<>();
        plan.path("resource").path(type).properties().forEach(entry -> principals.add(entry.getValue().path("principal_arn").asText()));
        return principals;
    }
}
