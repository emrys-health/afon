package health.emrys.afon.ops.tofu;

import health.emrys.afon.cdk.ComposedStack;
import health.emrys.afon.config.ConfigUtils;
import health.emrys.afon.config.StackId;
import health.emrys.afon.ops.ManageStackMain;
import health.emrys.afon.ops.config.OpsPropertyProvider;
import health.emrys.afon.project.ProjectStackUserProvider;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;

/**
 * Gives the {@code tofu-*} scripts the values of the secret variables of the plan of a stack, see {@link ComposedStack#planVariables}, as
 * lines {@code AFON_TF_VAR <name> <value in base64>}, which the script reads from its output and does not show.
 * Usage: {@code tofu-variables <stack-id>}.
 */
public class TofuVariablesMain {

    public static void main(String[] args) {
        if (args.length != 1) {
            System.err.println("Usage: tofu-variables <stack-id>");
            System.exit(1);
        }
        try {
            // before any property is read, as the cloud says which secret store has them
            ManageStackMain.useCloudOfStack(args[0]);
            Path stackDir = Path.of(ConfigUtils.stackDir(StackId.parse(args[0])));
            ComposedStack.planVariables(stackDir, OpsPropertyProvider::new, ProjectStackUserProvider::forActiveConfig)
                         .forEach((name, value) -> System.out.println(
                             "AFON_TF_VAR " + name + " " + Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))));
        } catch (IllegalArgumentException | IllegalStateException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }
}
