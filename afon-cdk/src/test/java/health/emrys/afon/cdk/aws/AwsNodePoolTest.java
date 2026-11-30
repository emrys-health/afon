package health.emrys.afon.cdk.aws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import health.emrys.afon.cdk.SynthesisSupport;
import health.emrys.afon.config.StackId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The EKS nodes are those of {@code AWS_EKS_NODE_POOL}. */
class AwsNodePoolTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode nodeGroup(Path dir, Map<String, String> config) throws Exception {
        JsonNode plan = JSON.readTree(SynthesisSupport.synthesise(StackId.parse("aws-full"), dir, config));
        return plan.path("resource").path("aws_eks_node_group").elements().next();
    }

    private static JsonNode block(JsonNode node) {
        return node.isArray() ? node.get(0) : node;
    }

    @Test
    void theNodesAreOfTheDefaultSizeWhenNoNodePoolIsConfigured(@TempDir Path dir) throws Exception {
        JsonNode group = nodeGroup(dir, Map.of());

        assertThat(group.path("instance_types").get(0).asText()).isEqualTo("r6i.xlarge");
        assertThat(block(group.path("scaling_config")).path("desired_size").asInt()).isEqualTo(3);
    }

    @Test
    void theNodesAreThoseOfTheConfiguredNodePool(@TempDir Path dir) throws Exception {
        JsonNode group = nodeGroup(dir, Map.of("AWS_EKS_NODE_POOL", "instanceType:r6i.2xlarge,nodeCount:2"));

        assertThat(group.path("instance_types").get(0).asText()).isEqualTo("r6i.2xlarge");
        JsonNode scaling = block(group.path("scaling_config"));
        assertThat(scaling.path("desired_size").asInt()).isEqualTo(2);
        assertThat(scaling.path("min_size").asInt()).isEqualTo(2);
        assertThat(scaling.path("max_size").asInt()).isEqualTo(2);
    }
}
