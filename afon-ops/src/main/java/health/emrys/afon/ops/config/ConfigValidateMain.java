package health.emrys.afon.ops.config;

import health.emrys.afon.cdk.StackDefinitions;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.ConfigUtils;
import health.emrys.afon.config.StackId;
import health.emrys.afon.config.StackRole;
import org.jspecify.annotations.Nullable;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The command {@code config-validate [-s <stack-id>]}, see {@link ConfigValidator}.  The stack can also be given by the launchers' {@code --stack},
 * or {@code AFON_STACK}, and the cloud by their {@code --cloud}.  Exits with 1 if there are errors.
 */
public class ConfigValidateMain {

    private static final String USAGE = "Usage: config-validate [-s|--stack <stack-id>]";

    public static void main(String[] args) {
        Path configDir = Path.of(ConfigUtils.configDir());
        if (!Files.isDirectory(configDir)) {
            System.err.println("Missing config dir " + configDir);
            System.exit(1);
        }
        AfonCloud cloud = ConfigUtils.cloudPropertySet()
            ? AfonCloud.valueOf(ConfigUtils.cloudPropertyValue().toUpperCase()) : null;
        StackId stack = stack(args, cloud);
        List<AfonCloud> clouds = cloud != null ? List.of(cloud) : Arrays.asList(AfonCloud.values());
        System.out.println("Validating config files in " + configDir
                           + (stack != null ? " for stack " + stack : " for clouds " + clouds));
        List<ConfigValidator.Result> results = new ConfigValidator(configDir).validate(clouds, stack);
        print(results, System.out);
        long errors = results.stream().filter(result -> result.severity() == ConfigValidator.Severity.ERROR).count();
        if (errors > 0) {
            System.out.println("Validation failed: " + errors + " error(s)");
            System.exit(1);
        }
        System.out.println("Validation passed" + (stack == null ? ": give a stack, -s <stack-id>, to fail on what it is missing" : ""));
    }

    static @Nullable StackId stack(String[] args, @Nullable AfonCloud cloud) {
        String named = System.getProperty(ConfigUtils.AFON_STACK_PROPERTY, System.getenv(ConfigUtils.AFON_STACK_ENV));
        for (int i = 0; i < args.length; i++) {
            if ((args[i].equals("-s") || args[i].equals("--stack")) && i + 1 < args.length) {
                named = args[++i];
            } else {
                throw new IllegalArgumentException(USAGE);
            }
        }
        if (named == null || named.isBlank()) {
            return null;
        }
        String id = named.trim();
        if (cloud != null && StackRole.of(id.toLowerCase()).isPresent()) {
            id = cloud + "-" + id;
        }
        StackId stack = StackDefinitions.resolve(StackId.parse(id));
        if (cloud != null && stack.cloud() != cloud) {
            throw new IllegalArgumentException("Stack " + stack + " is not of the cloud " + cloud);
        }
        StackDefinitions.get(stack);
        return stack;
    }

    static void print(List<ConfigValidator.Result> results, PrintStream out) {
        Map<String, List<ConfigValidator.Result>> byFile = new TreeMap<>();
        results.forEach(result -> byFile.computeIfAbsent(result.file(), file -> new java.util.ArrayList<>()).add(result));
        byFile.forEach((file, ofFile) -> {
            out.println(file);
            ofFile.stream().sorted(java.util.Comparator.comparing(ConfigValidator.Result::severity))
                  .forEach(result -> out.println("  " + result.severity() + ": " + result.message()));
        });
    }
}
