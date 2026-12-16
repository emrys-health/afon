package health.emrys.afon.cdk;

import health.emrys.afon.cdk.components.*;
import health.emrys.afon.config.StackComponentId;

import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * The kinds of {@link StackComponent} that the stacks can be composed of, by the names with which the stacks file refers to
 * them, ie the class names without {@code Component}, eg {@code Polaris}.  A name creates a new component each time, as
 * a component holds what it deploys.
 * <p>
 * This is the only place that maps the names of the stacks file to the components of the code: {@link StackDefinitions} asks
 * it for the component of each name in the file.
 */
public final class StackComponents {

    private static final Map<StackComponentId, Supplier<StackComponent>> COMPONENTS = new EnumMap<>(StackComponentId.class);

    static {
        COMPONENTS.put(StackComponentId.KEYCLOAK, KeycloakComponent::new);
        COMPONENTS.put(StackComponentId.POLARIS, PolarisComponent::new);
        COMPONENTS.put(StackComponentId.JUPYTER, JupyterComponent::new);
        COMPONENTS.put(StackComponentId.NETWORK_POLICIES, NetworkPoliciesComponent::new);
        COMPONENTS.put(StackComponentId.SPARK_OPERATOR, SparkOperatorComponent::new);
        COMPONENTS.put(StackComponentId.SPARK, SparkComponent::new);
        COMPONENTS.put(StackComponentId.CRD_CLEANUP, CrdCleanupComponent::new);
        COMPONENTS.put(StackComponentId.TRINO, TrinoComponent::new);
        COMPONENTS.put(StackComponentId.MONITORING, MonitoringComponent::new);
        COMPONENTS.put(StackComponentId.TETRAGON, TetragonComponent::new);
        COMPONENTS.put(StackComponentId.KYVERNO, KyvernoComponent::new);
        COMPONENTS.put(StackComponentId.LOGGING, LoggingComponent::new);
        COMPONENTS.put(StackComponentId.GIT, GitComponent::new);
        COMPONENTS.put(StackComponentId.SNOWFLAKE, SnowflakeComponent::new);
    }

    private StackComponents() {
    }

    /**
     * @return the names of the components, in order
     */
    public static Set<String> names() {
        return COMPONENTS.keySet().stream().map(StackComponentId::toString)
                         .collect(Collectors.collectingAndThen(Collectors.toCollection(TreeSet::new), Collections::unmodifiableSet));
    }

    /**
     * @return the id of the kind of component, or empty if it is not among them
     */
    public static Optional<StackComponentId> idOf(StackComponent component) {
        return COMPONENTS.entrySet().stream()
                         .filter(entry -> entry.getValue().get().getClass().equals(component.getClass()))
                         .map(Map.Entry::getKey).findFirst();
    }

    /**
     * @return the name of the kind of component, by which the stacks file refers to it, or empty if it is not among them
     */
    public static Optional<String> nameOf(StackComponent component) {
        return idOf(component).map(StackComponentId::toString);
    }

    /**
     * @return what creates the component with the name, or empty if there is none
     */
    public static Optional<Supplier<StackComponent>> find(String name) {
        return COMPONENTS.entrySet().stream()
                         .filter(entry -> entry.getKey().toString().equals(name))
                         .map(Map.Entry::getValue).findFirst();
    }
}
