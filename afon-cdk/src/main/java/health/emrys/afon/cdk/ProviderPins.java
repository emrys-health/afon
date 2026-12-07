package health.emrys.afon.cdk;

import io.cdktn.cdktn.TerraformStack;
import software.constructs.IConstruct;

import java.util.Map;

/**
 * The exact versions of the Terraform providers that the stacks require, set as overrides of the {@code required_providers} of the plan.
 * <p>
 * The version a provider has by default is that of the cdktn bindings, which moves with the bindings, and a provider whose version
 * moves changes what tofu does with the stacks already deployed.  These are the versions the stacks were deployed with, so that
 * the move to cdktn changed no provider.  They are raised on purpose, one provider at a time, not by raising the bindings.
 * <p>
 * The {@code source} is as in the plans of the stacks deployed, so that the plan is the same as before, eg {@code null} and not
 * {@code hashicorp/null}.
 */
public final class ProviderPins {

    public static final String GOOGLE_VERSION     = "6.41.0";
    public static final String HELM_VERSION       = "3.0.1";
    public static final String KUBERNETES_VERSION = "2.37.1";
    public static final String NULL_VERSION       = "3.2.4";

    private ProviderPins() {
    }

    public static void google(IConstruct scope) {
        pin(scope, "google", "google", GOOGLE_VERSION);
    }

    public static void helm(IConstruct scope) {
        pin(scope, "helm", "helm", HELM_VERSION);
    }

    public static void kubernetes(IConstruct scope) {
        pin(scope, "kubernetes", "kubernetes", KUBERNETES_VERSION);
    }

    public static void nullProvider(IConstruct scope) {
        pin(scope, "null", "null", NULL_VERSION);
    }

    private static void pin(IConstruct scope, String name, String source, String version) {
        TerraformStack.of(scope).addOverride("terraform.required_providers." + name, Map.of("source", source, "version", version));
    }
}
