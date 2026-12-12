package health.emrys.afon.ops.tofu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The resources that a tofu state file records. */
public final class TofuResources {

    private TofuResources() {
    }

    /**
     * @param kept the addresses of the resources that outlive the stack, eg {@code aws_ebs_volume.retained_gitea_volume}
     * @return the addresses of the resources that the state lists as deployed, except those kept: data sources are not resources of
     * the cloud, and an entry without instances is deployed nowhere.  An empty state file is an empty state, as it is for tofu.
     * @throws IllegalStateException if the state cannot be read
     */
    public static List<String> managedResourcesLeft(Path tfState, List<String> kept) {
        List<String> left = new ArrayList<>();
        try {
            String content = Files.readString(tfState);
            if (content.isBlank()) {
                return left;
            }
            for (JsonNode resource : new ObjectMapper().readTree(content).path("resources")) {
                if (!"managed".equals(resource.path("mode").asText("managed")) || resource.path("instances").isEmpty()) {
                    continue;
                }
                String module  = resource.path("module").asText("");
                String address = (module.isEmpty() ? "" : module + ".") + resource.path("type").asText() + "." + resource.path("name").asText();
                if (!kept.contains(address)) {
                    left.add(address);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the tofu state " + tfState + " to check that nothing is left of the stack, "
                                            + "so it is not deleted: " + e.getMessage(), e);
        }
        return left;
    }

    /**
     * @return the addresses of the resources of which the state has an instance marked as tainted, eg as its creation did not finish
     * @throws IllegalStateException if the state cannot be read
     */
    static List<String> tainted(Path tfState) {
        List<String> tainted = new ArrayList<>();
        try {
            String content = Files.readString(tfState);
            if (content.isBlank()) {
                return tainted;
            }
            for (JsonNode resource : new ObjectMapper().readTree(content).path("resources")) {
                for (JsonNode instance : resource.path("instances")) {
                    if ("tainted".equals(instance.path("status").asText())) {
                        String module = resource.path("module").asText("");
                        tainted.add((module.isEmpty() ? "" : module + ".") + resource.path("type").asText() + "."
                                    + resource.path("name").asText());
                        break;
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the tofu state " + tfState + ": " + e.getMessage(), e);
        }
        return tainted;
    }
}
