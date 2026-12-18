package health.emrys.afon.cdk;

import io.cdktn.cdktn.TerraformStack;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.AfonUserProvider;
import health.emrys.afon.config.StackId;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The context that a {@link StackComponent} is deployed with: the stack that holds its resources,
 * the platform it is deployed to and the config, as well as the components already deployed, which it may depend on.
 */
public class StackContext {

    private final TerraformStack                              stack;
    private final StackId                                     stackId;
    private final CloudPlatform                               platform;
    private final AfonPropertyProvider                        properties;
    private final AfonUserProvider                            users;
    private DockerImageResolver                                images;
    private final Map<Class<? extends StackComponent>, StackComponent> deployed = new LinkedHashMap<>();
    private final Set<Class<? extends StackComponent>> planned = new HashSet<>();

    public StackContext(TerraformStack stack, StackId stackId, CloudPlatform platform, AfonPropertyProvider properties,
                        AfonUserProvider users) {
        this.stack      = stack;
        this.stackId    = stackId;
        this.platform   = platform;
        this.properties = properties;
        this.users      = users;
    }

    public TerraformStack stack() {
        return stack;
    }

    public StackId stackId() {
        return stackId;
    }

    public CloudPlatform platform() {
        return platform;
    }

    public AfonPropertyProvider properties() {
        return properties;
    }

    public AfonUserProvider users() {
        return users;
    }

    /**
     * @return the references to deploy the Docker images by, in the image registry of the cloud of the stack if it has one
     */
    public DockerImageResolver images() {
        if (images == null) {
            images = DockerImageResolver.of(properties, stackId.cloud());
        }
        return images;
    }

    /**
     * Says which components the stack is to have, so that one deployed before another it works with, which the order of the stack cannot change, knows of it.
     */
    public void plan(Iterable<? extends StackComponent> components) {
        components.forEach(component -> planned.add(component.getClass()));
    }

    /**
     * @return whether the stack has a component of the type, whether it is deployed yet or not
     */
    public boolean isPlanned(Class<? extends StackComponent> type) {
        return planned.contains(type) || deployed.containsKey(type);
    }

    /**
     * Deploys the component, which is then found by those deployed after it.  A component is deployed once.
     */
    public <T extends StackComponent> T deploy(T component) {
        if (deployed.containsKey(component.getClass())) {
            throw new IllegalStateException(component.getClass().getSimpleName() + " is already deployed to " + stackId);
        }
        component.deploy(this);
        deployed.put(component.getClass(), component);
        return component;
    }

    /**
     * @return the component of the type if it was deployed, eg to depend on it if the stack has it
     */
    public <T extends StackComponent> Optional<T> find(Class<T> type) {
        return Optional.ofNullable(type.cast(deployed.get(type)));
    }

    /**
     * @return the component of the type
     * @throws IllegalStateException if it was not deployed before, eg because it is not part of the stack
     */
    public <T extends StackComponent> T require(Class<T> type) {
        return find(type).orElseThrow(() -> new IllegalStateException(
            type.getSimpleName() + " is required but not deployed to " + stackId));
    }
}
