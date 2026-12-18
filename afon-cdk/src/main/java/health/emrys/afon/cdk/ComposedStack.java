package health.emrys.afon.cdk;

import health.emrys.afon.cdk.hcl.HclHelmAttributes;
import health.emrys.afon.cdk.hcl.HclKeywords;
import health.emrys.afon.cdk.hcl.HclStrings;
import io.cdktn.cdktn.App;
import io.cdktn.cdktn.AppConfig;
import io.cdktn.cdktn.LocalBackend;
import io.cdktn.cdktn.LocalBackendConfig;
import io.cdktn.cdktn.TerraformStack;
import health.emrys.afon.cdk.aws.AwsCloudProvider;
import health.emrys.afon.cdk.azure.AzureCloudProvider;
import health.emrys.afon.cdk.components.KeycloakComponent;
import health.emrys.afon.cdk.components.PolarisComponent;
import health.emrys.afon.cdk.gcp.GcpCloudProvider;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.ConfigUtils;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.AfonUserProvider;
import health.emrys.afon.project.ProjectStackUserProvider;
import health.emrys.afon.config.FilePropertyProvider;
import health.emrys.afon.config.StackId;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.constructs.Construct;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static health.emrys.afon.cdk.StackDefinitions.isKeyCloakExternal;
import static health.emrys.afon.config.ConfigUtils.tfStatePath;

/**
 * A stack composed of the {@link StackComponent}s of its {@link StackDefinition}, deployed in order to the cloud of its
 * {@link StackId}, each taking the config of that cloud.  Each stack has its own plan dir
 * {@link ConfigUtils#stackDir(StackId)} and tofu state {@link ConfigUtils#tfStatePath(StackId)}.
 */
public class ComposedStack extends TerraformStack {

    private static final Logger logger = LoggerFactory.getLogger(ComposedStack.class);

    private final StackContext context;

    public ComposedStack(@NonNull Construct scope, @NonNull StackDefinition definition, AfonPropertyProvider properties,
                         AfonUserProvider users) {
        super(scope, definition.id().toString());
        StackId       stackId  = definition.id();
        configureLocalBackend(stackId);
        CloudPlatform platform = platformOf(this, definition, properties);
        context = new StackContext(this, stackId, platform, properties, users);
        List<StackComponent> components = definition.componentsFor(properties);
        context.plan(components);
        components.forEach(context::deploy);
        if (context.find(KeycloakComponent.class).isEmpty() && context.find(PolarisComponent.class).isPresent()) {
            logger.info("Stack {} deploys no KeyCloak, but uses the one at {} ({}), which the {}-keycloak stack deploys{}",
                        stackId, properties.getOidcDomainName(stackId.cloud()), properties.getOidcDomainProperty(stackId.cloud()),
                        stackId.cloud(), isKeyCloakExternal(stackId.cloud(), properties)
                        ? ", as configured by " + stackId.cloud().toString().toUpperCase() + "_KEYCLOAK_EXTERNAL=true" : "");
        }
    }

    private static CloudPlatform platformOf(TerraformStack stack, StackDefinition definition, AfonPropertyProvider properties) {
        return switch (definition.id().cloud()) {
            case AWS -> AwsCloudProvider.bootstrap(stack, definition.id(), properties, definition.pinsEgressIp(properties));
            case AZURE -> AzureCloudProvider.bootstrap(stack, definition.id(), properties, definition.pinsEgressIp(properties));
            case GCP -> GcpCloudProvider.bootstrap(stack, definition.id(), properties, definition.pinsEgressIp(properties));
        };
    }

    private void configureLocalBackend(StackId stackId) {
        String localBackendPath = tfStatePath(stackId);
        logger.info("Using local backend {}", localBackendPath);
        new LocalBackend(this,
                         LocalBackendConfig.builder()
                                           .path(localBackendPath)
                                           .build());
    }

    /**
     * @return what the stack was deployed with, eg to find the components deployed
     */
    public StackContext context() {
        return context;
    }

    /**
     * Synthesises the plan of the stack into its dir, see {@link health.emrys.afon.config.ConfigUtils#stackDir}, without
     * deploying it, eg to check that the config dir has all the properties the stack needs.
     */
    public static ComposedStack synthesise(StackId stackId, AfonPropertyProvider properties, AfonUserProvider users) {
        App app = new App(AppConfig.builder().outdir(ConfigUtils.afonCkdtf()).build());
        ComposedStack stack = new ComposedStack(app, StackDefinitions.get(stackId), properties, users);
        app.synth();
        return stack;
    }

    /**
     * Synthesises the plan of the stack in HCL, into {@code <dir>/cdk.tf} and its assets, without deploying it.  Its backend is
     * that of the stack, ie the tofu state {@link ConfigUtils#tfStatePath(StackId)}.
     *
     * @param dir the dir to export to, other than one with a plan in JSON, which the HCL would declare again
     * @return the dir the stack was exported to
     * @throws IllegalArgumentException if {@code dir} has a plan in JSON
     */
    public static Path exportHcl(StackId stackId, AfonPropertyProvider properties, AfonUserProvider users, Path dir) {
        if (Files.exists(dir.resolve("cdk.tf.json"))) {
            throw new IllegalArgumentException(dir + " has a plan in JSON, which the HCL would declare again: export to another dir");
        }
        try {
            // synthesised apart, as the app writes into stacks/<stack-id> of its out dir, with a manifest
            Path out = Files.createTempDirectory("afon-hcl");
            try {
                App app = new App(AppConfig.builder().outdir(out.toString()).hclOutput(true).build());
                new ComposedStack(app, StackDefinitions.get(stackId), properties, users);
                app.synth();
                Path stackDir = out.resolve("stacks").resolve(stackId.toString());
                Path hcl      = stackDir.resolve("cdk.tf");
                Files.writeString(hcl, HclKeywords.unquote(HclHelmAttributes.apply(HclStrings.escapeLineBreaks(Files.readString(hcl)))));
                copy(stackDir, dir);
            } finally {
                // it holds the secrets of the plan
                delete(out);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return dir;
    }

    private static void copy(Path from, Path to) throws IOException {
        try (Stream<Path> paths = Files.walk(from)) {
            for (Path path : paths.toList()) {
                Path target = to.resolve(from.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    /**
     * @param args the id of the stack, {@code <stack-id>}
     */
    public static void main(String[] args) {
        if (args.length != 1) {
            throw new IllegalArgumentException("Usage: ComposedStack <stack-id>, eg aws-full");
        }
        synthesise(StackDefinitions.resolve(StackId.parse(args[0])), new FilePropertyProvider(), ProjectStackUserProvider.forActiveConfig());
    }
}
