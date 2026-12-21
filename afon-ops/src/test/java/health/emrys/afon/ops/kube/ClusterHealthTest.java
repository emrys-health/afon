package health.emrys.afon.ops.kube;

import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.models.V1Node;
import io.kubernetes.client.openapi.models.V1NodeCondition;
import io.kubernetes.client.openapi.models.V1NodeSpec;
import io.kubernetes.client.openapi.models.V1NodeStatus;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ClusterHealthTest {

    private static V1Node node(String name, String ready) {
        return new V1Node().metadata(new V1ObjectMeta().name(name))
            .status(new V1NodeStatus().addConditionsItem(new V1NodeCondition().type("Ready").status(ready)));
    }

    @Test
    void isHealthyWithAReadyNode() {
        assertThat(ClusterHealth.problem(() -> List.of(node("a", "False"), node("b", "True")))).isEmpty();
    }

    @Test
    void isUnhealthyWithNoReadyNode() {
        assertThat(ClusterHealth.problem(() -> List.of(node("a", "False"), node("b", "Unknown"))))
            .hasValueSatisfying(p -> assertThat(p).contains("none of the 2 node(s) of the cluster is Ready and schedulable").contains("a (NotReady), b (NotReady)"));
    }

    @Test
    void isUnhealthyIfEveryReadyNodeIsCordoned() {
        V1Node cordoned = node("a", "True");
        cordoned.setSpec(new V1NodeSpec().unschedulable(true));
        assertThat(ClusterHealth.problem(() -> List.of(cordoned)))
            .hasValueSatisfying(p -> assertThat(p).contains("every node of the cluster is cordoned").contains("kubectl uncordon").contains("a"));
        V1Node open = node("b", "True");
        assertThat(ClusterHealth.problem(() -> List.of(cordoned, open))).isEmpty();
    }

    @Test
    void isUnhealthyWithNoNodes() {
        assertThat(ClusterHealth.problem(List::of)).hasValue("it has no nodes");
    }

    @Test
    void isUnhealthyIfTheApiServerRefuses() {
        assertThat(ClusterHealth.problem(() -> { throw new ApiException(401, "Unauthorized"); }))
            .hasValueSatisfying(p -> assertThat(p).contains("cannot be reached or refuses us").contains("401"));
    }

    @Test
    void isUnhealthyIfTheApiServerCannotBeReached() {
        assertThat(ClusterHealth.problem(() -> { throw new IllegalStateException("timed out"); }))
            .hasValueSatisfying(p -> assertThat(p).contains("cannot be reached").contains("timed out"));
    }

    @Test
    void isUnhealthyIfTheKubeConfigIsMissing() {
        assertThat(ClusterHealth.problemOf("/nonexistent/kube.config"))
            .hasValueSatisfying(p -> assertThat(p).contains("kube config"));
    }
}
