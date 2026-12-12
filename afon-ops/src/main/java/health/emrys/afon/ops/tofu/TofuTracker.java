package health.emrys.afon.ops.tofu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import health.emrys.afon.ops.synth.CloudDeletes;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the output of {@code tofu apply} for the resources that it started to create, so that, if it is interrupted, those that its
 * state does not record can be named: not every provider records a resource before it is created, while the cloud carries on
 * creating it.
 */
public class TofuTracker extends OutputStream {

    private static final Pattern COLOUR   = Pattern.compile("\u001B\\[[0-9;]*m");
    /** eg {@code aws_vpc.eksVpc: Creating...}, with the index of a resource with a count or a for_each left out */
    private static final Pattern CREATING = Pattern.compile("^([\\w.-]+?)(?:\\[[^]]*])?: Creating\\.\\.\\.");

    private static final List<String> CLUSTER_TYPES =
        List.of("azurerm_kubernetes_cluster", "aws_eks_cluster", "google_container_cluster");

    private final Path stackDir;
    private final Set<String> started = new LinkedHashSet<>();
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();

    /** @param stackDir the stack dir that tofu applies, named by the stack id, in the {@code stacks} dir next to the states */
    public TofuTracker(Path stackDir) {
        this.stackDir = stackDir;
    }

    public String stackId() {
        return stackDir.getFileName().toString();
    }

    @Override
    public synchronized void write(int b) {
        if (b != '\n') {
            line.write(b);
            return;
        }
        Matcher creating = CREATING.matcher(COLOUR.matcher(line.toString(StandardCharsets.UTF_8)).replaceAll("").strip());
        if (creating.find()) {
            started.add(creating.group(1));
        }
        line.reset();
    }

    /**
     * @return the resources that tofu started to create but that its state does not have, each as its address followed by the name
     * that the plan gives it, if it states one.  All that it started, if the state cannot be read.
     */
    public synchronized List<String> unrecorded() {
        Path tfState = tfState();
        Set<String> recorded = new LinkedHashSet<>();
        try {
            if (Files.exists(tfState)) {
                recorded.addAll(TofuResources.managedResourcesLeft(tfState, List.of()));
            }
        } catch (IllegalStateException e) {
            // nothing can be told to be recorded
            recorded.clear();
        }
        JsonNode plan = plan();
        return started.stream().filter(address -> !recorded.contains(address)).map(address -> described(plan, address)).toList();
    }

    /** @return what the tofu state has of the managed cluster of the stack, as a sentence */
    public synchronized String clusterState() {
        Path tfState = tfState();
        List<String> recorded = List.of();
        List<String> tainted = List.of();
        try {
            if (Files.exists(tfState)) {
                recorded = TofuResources.managedResourcesLeft(tfState, List.of()).stream().filter(TofuTracker::isCluster).toList();
                tainted = TofuResources.tainted(tfState);
            }
        } catch (IllegalStateException e) {
            return "The state of the cluster cannot be told, as the tofu state cannot be read.";
        }
        JsonNode plan = plan();
        if (!recorded.isEmpty()) {
            String address = recorded.get(0);
            return "The cluster " + clusterName(plan, address) + " is in the tofu state"
                   + (tainted.contains(address) ? ", marked as tainted: tofu did not finish creating it." : ".");
        }
        return started.stream().filter(TofuTracker::isCluster).findFirst()
            .map(address -> "The cluster " + clusterName(plan, address) + " is not in the tofu state, but the cloud may be creating it.")
            .orElse("No cluster is in the tofu state, as none was being created.");
    }

    private static boolean isCluster(String address) {
        return CLUSTER_TYPES.stream().anyMatch(type -> address.startsWith(type + "."));
    }

    private static String clusterName(JsonNode plan, String address) {
        int dot = address.indexOf('.');
        String name = plan.path("resource").path(address.substring(0, dot)).path(address.substring(dot + 1)).path("name").asText("");
        return name.isEmpty() || name.contains("${") ? address : name;
    }

    private Path tfState() {
        return stackDir.toAbsolutePath().getParent().resolveSibling("terraform." + stackId() + ".tfstate");
    }

    private JsonNode plan() {
        ObjectMapper mapper = new ObjectMapper();
        try {
            return mapper.readTree(stackDir.resolve("cdk.tf.json").toFile());
        } catch (IOException e) {
            return mapper.missingNode();
        }
    }

    private static String described(JsonNode plan, String address) {
        int dot = address.indexOf('.');
        String type = address.substring(0, Math.max(dot, 0));
        String id = address.substring(dot + 1);
        String delete = CloudDeletes.of(plan, type, id).map(command -> "\n  delete it with: " + command).orElse("");
        JsonNode resource = plan.path("resource").path(type).path(id);
        for (JsonNode value : List.of(resource.path("name"), resource.path("tags").path("Name"), resource.path("account_id"))) {
            String name = value.asText("");
            // a name that tofu works out is not known from the plan
            if (!name.isEmpty() && !name.contains("${")) {
                return address + " (" + name + ")" + delete;
            }
        }
        return address + delete;
    }
}
