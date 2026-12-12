package health.emrys.afon.ops.tofu;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TofuResourcesTest {

    @TempDir
    Path cdktf;

    private Path state(String content) throws IOException {
        return Files.writeString(Files.createTempFile(cdktf, "terraform.", ".tfstate"), content);
    }

    @Test
    void listsOnlyTheManagedResourcesThatAreDeployedAndNotKept() throws IOException {
        Path tfState = state("""
            {"version": 4, "resources": [
              {"mode": "data", "type": "aws_region", "name": "current", "instances": [{"attributes": {}}]},
              {"mode": "managed", "type": "aws_ebs_volume", "name": "retained_gitea_volume", "instances": [{"attributes": {}}]},
              {"mode": "managed", "type": "aws_vpc", "name": "eksVpc", "instances": [{"attributes": {}}]},
              {"mode": "managed", "type": "aws_eks_cluster", "name": "eksCluster", "instances": [{"attributes": {}}]},
              {"module": "module.net", "mode": "managed", "type": "aws_subnet", "name": "private", "instances": [{"attributes": {}}]},
              {"mode": "managed", "type": "aws_route_table", "name": "gone", "instances": []}
            ]}""");

        assertThat(TofuResources.managedResourcesLeft(tfState, List.of("aws_ebs_volume.retained_gitea_volume")))
            .containsExactly("aws_vpc.eksVpc", "aws_eks_cluster.eksCluster", "module.net.aws_subnet.private");
        assertThat(TofuResources.managedResourcesLeft(tfState, List.of())).contains("aws_ebs_volume.retained_gitea_volume").hasSize(4);
    }

    @Test
    void anEmptyStateOrOneWithoutResourcesHasNothingLeft() throws IOException {
        assertThat(TofuResources.managedResourcesLeft(state(""), List.of())).isEmpty();
        assertThat(TofuResources.managedResourcesLeft(state("{\"version\": 4, \"resources\": []}"), List.of())).isEmpty();
    }

    @Test
    void failsOnAStateThatCannotBeRead() throws IOException {
        Path tfState = state("this is not json");

        assertThatThrownBy(() -> TofuResources.managedResourcesLeft(tfState, List.of()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Could not read the tofu state");
    }
}
