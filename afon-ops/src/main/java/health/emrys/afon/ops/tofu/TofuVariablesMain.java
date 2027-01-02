package health.emrys.afon.ops.tofu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import health.emrys.afon.cdk.ComposedStack;
import health.emrys.afon.config.ConfigUtils;
import health.emrys.afon.config.StackId;
import health.emrys.afon.ops.ManageStackMain;
import health.emrys.afon.ops.config.OpsPropertyProvider;
import health.emrys.afon.project.ProjectStackUserProvider;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Gives the {@code tofu-*} scripts the values of the secret variables of the plan of a stack, see {@link ComposedStack#planVariables}, as
 * lines {@code AFON_TF_VAR <name> <value in base64>}, which the script reads from its output and does not show.
 * Usage: {@code tofu-variables <stack-id>}.
 * <p>
 * The values are secrets, so only the scripts, which say so with {@link #SCRIPT_ENV}, are given them.  Run by hand, it shows instead
 * which properties of the plan each variable stands for, with no value.
 */
public class TofuVariablesMain {

    /** The env that the scripts set to {@code true}, as they read the values rather than show them */
    static final String SCRIPT_ENV = "AFON_TOFU_SCRIPT";

    private static final Pattern VARIABLE = Pattern.compile("var\\.(afon_secret_[0-9a-f]+)");

    public static void main(String[] args) {
        if (args.length != 1) {
            System.err.println("Usage: tofu-variables <stack-id>");
            System.exit(1);
        }
        try {
            if (!"true".equals(System.getenv(SCRIPT_ENV))) {
                // from the plan alone, so that no secret is read
                Path plan = Path.of(ConfigUtils.stackDir(StackId.parse(args[0]))).resolve("cdk.tf.json");
                properties(Files.readString(plan)).forEach((name, properties) -> System.out.println(name + "  " + String.join(", ", properties)));
                return;
            }
            // before any property is read, as the cloud says which secret store has them
            ManageStackMain.useCloudOfStack(args[0]);
            Path stackDir = Path.of(ConfigUtils.stackDir(StackId.parse(args[0])));
            ComposedStack.planVariables(stackDir, OpsPropertyProvider::new, ProjectStackUserProvider::forActiveConfig)
                         .forEach((name, value) -> System.out.println(
                             "AFON_TF_VAR " + name + " " + Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))));
        } catch (IOException e) {
            System.err.println("Cannot read the plan of " + args[0] + ", synthesise it first, eg with manage-stack validate: " + e.getMessage());
            System.exit(1);
        } catch (IllegalArgumentException | IllegalStateException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }

    /**
     * @param plan the content of a {@code cdk.tf.json}
     * @return the properties of the plan that each secret variable is used in, eg the keys of a Kubernetes secret
     */
    static Map<String, Set<String>> properties(String plan) throws IOException {
        Map<String, Set<String>> found = new TreeMap<>();
        collect(new ObjectMapper().readTree(plan), "", found);
        return found;
    }

    private static void collect(JsonNode node, String property, Map<String, Set<String>> found) {
        if (node.isTextual()) {
            VARIABLE.matcher(node.asText()).results()
                    .forEach(match -> found.computeIfAbsent(match.group(1), name -> new TreeSet<>()).add(property));
        } else if (node.isArray()) {
            node.forEach(item -> collect(item, property, found));
        } else {
            node.properties().forEach(field -> {
                // eg a sensitive value of a Helm release, which is a name and a value
                boolean named = field.getKey().equals("value") && node.path("name").isTextual();
                collect(field.getValue(), named ? node.path("name").asText() : field.getKey(), found);
            });
        }
    }
}
