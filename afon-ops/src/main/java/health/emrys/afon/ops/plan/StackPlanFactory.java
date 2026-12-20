package health.emrys.afon.ops.plan;

import health.emrys.afon.cdk.azure.AzureWorkloadIdentity;
import health.emrys.afon.cdk.StackComponent;
import health.emrys.afon.cdk.StackDefinition;
import health.emrys.afon.cdk.StackDefinitions;
import health.emrys.afon.cdk.components.KeycloakComponent;
import health.emrys.afon.cdk.components.PolarisComponent;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonCloudProperty;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.StackId;
import health.emrys.afon.ops.plan.ComponentPlan.Endpoint;
import health.emrys.afon.ops.steps.StackAction;
import health.emrys.afon.ops.steps.StackFilter;
import health.emrys.afon.ops.steps.Step;
import health.emrys.afon.ops.steps.StepOperations;
import health.emrys.afon.ops.steps.StepsProvider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;


/**
 * Provides the steps for each action on each stack, derived from the {@link StackDefinition} of the stack and
 * the {@link ComponentPlan} associated to the components it is composed of,
 * so that every stack defined in {@link StackDefinitions} can be run by {@code manage-stack}.
 * <p>
 * The stack is deployed as a whole, by {@link StepOperations#deployStack}, which applies the plan of all its components,
 * so the steps derived from the plans of each component are combined, based on the {@link StackAction}:
 * <ul>
 *   <li>every action starts by checking the login to the cloud, {@code check_<cloud>_login}, then that the databases its components
 *       use have their host set in the active config, {@code check_<stack>_databases_configured}, if they use any, before
 *       anything is deleted or deployed;</li>
 *   <li>{@code delete}: just the stack, and the legacy stack of its cloud; or every stack of the cloud for {@code <cloud>-all};</li>
 *   <li>{@code deploy}: delete the stacks conflicting with it, check the KeyCloak it uses if it has none of its own, deploy it,
 *       wait for what its components need, then report it complete;</li>
 *   <li>{@code setup}: as deploy, then what each component configures, in the order of the components, then report it complete.</li>
 * </ul>
 * <p>
 * Stacks run side by side, unless they conflict, ie they hold a common exclusive resource, such as the DNS record of a domain
 * name, or the pinned egress IP, which only one running stack can hold, see {@link #heldResources}.  So deploying or setting up a
 * stack first deletes the stacks it conflicts with, eg deploying a stack with Polaris deletes the running stack that also holds the
 * Polaris domain name, but not one that holds neither.  It only deletes the stack itself, if running, unless told to replace the
 * other conflicting stacks too, else it fails, naming them, before deleting any.
 * Deleting a stack deletes just that stack, and deleting {@code <cloud>-all} deletes every stack of the cloud.
 */
public class StackPlanFactory {

    private final ComponentPlanRegistry registry;

    public StackPlanFactory() {
        this(ComponentPlanRegistry.standard());
    }

    public StackPlanFactory(ComponentPlanRegistry registry) {
        this.registry = registry;
    }

    /**
     * @param replace whether deploying or setting up the stack replaces the other stacks conflicting with it, else it fails,
     *                naming them, before deleting any
     * @return the steps provider of the action on the stack, or {@code null} if there is no such stack, or the action is not
     * supported for it
     */
    public StepsProvider stepsProviderFor(StackAction action, StackId stackId, boolean replace) {
        if (!supports(action, stackId)) {
            return null;
        }
        return ops -> steps(action, stackId, ops, replace);
    }

    /**
     * @return the actions supported by each stack, those deriving their steps, see {@link StackAction#derivesSteps}, in the order of {@link StackAction}: every stack of
     * {@link StackDefinitions}, and {@code <cloud>-all}, which only deletes
     */
    public SortedMap<StackId, List<StackAction>> supportedActions() {
        SortedMap<StackId, List<StackAction>> supported = new TreeMap<>();
        StackDefinitions.all().forEach(definition -> supported.put(definition.id(), StackAction.derivingSteps()));
        Arrays.stream(AfonCloud.values()).forEach(cloud -> supported.put(StackId.all(cloud), List.of(StackAction.DELETE)));
        return supported;
    }

    private boolean supports(StackAction action, StackId stackId) {
        List<StackAction> actions = supportedActions().get(stackId);
        return actions != null && actions.contains(action);
    }

    /**
     * @throws IllegalArgumentException if there is no such stack, or the action is not supported for it
     */
    public List<Step> steps(StackAction action, StackId stackId, StepOperations ops, boolean replace) {
        if (!supports(action, stackId)) {
            throw new IllegalArgumentException(String.format("Unsupported action '%s' on stack '%s'", action, stackId));
        }
        if (stackId.isAll()) {
            List<Step> steps = new ArrayList<>();
            steps.add(ops.checkLogin(stackId.cloud()));
            // every stack of the cloud is deleted, so the databases of all that are defined are needed
            List<StackComponent> all = StackDefinitions.all().stream().filter(d -> d.id().cloud() == stackId.cloud())
                                                       .flatMap(d -> d.componentsFor(ops.properties()).stream()).toList();
            checkDatabases(stackId, all, ops).ifPresent(steps::add);
            steps.add(ops.deleteStackIn(stackId.cloud()));
            steps.add(ops.deleteComplete(stackId));
            return steps;
        }
        List<StackComponent> components = StackDefinitions.get(stackId).componentsFor(ops.properties());
        return switch (action) {
            case DELETE -> deleteSteps(stackId, components, ops);
            case DEPLOY -> deploySteps(stackId, components, ops, replace, false);
            case SETUP -> deploySteps(stackId, components, ops, replace, true);
            case RUN -> throw new IllegalStateException("Unsupported action " + action);
        };
    }

    /**
     * @return the scenarios that the components of the stack can run once it is set up, by name, in the order of the components,
     * which is none for a stack that is not defined, or whose components have none
     * @throws IllegalStateException if more than one component has a scenario of the same name
     */
    public Map<String, StepsProvider> scenarios(StackId stackId, AfonPropertyProvider properties) {
        Map<String, StepsProvider> scenarios = new LinkedHashMap<>();
        if (StackDefinitions.find(stackId).isEmpty()) {
            return scenarios;
        }
        for (StackComponent component : StackDefinitions.get(stackId).componentsFor(properties)) {
            registry.of(component).scenarioSteps(stackId.cloud()).forEach((name, steps) -> {
                if (scenarios.putIfAbsent(name, steps) != null) {
                    throw new IllegalStateException(String.format(
                        "Stack %s has more than one scenario named '%s'", stackId, name));
                }
            });
        }
        return scenarios;
    }

    /**
     * @return the steps of the scenario of the stack
     * @throws IllegalArgumentException if the stack has no such scenario
     */
    public List<Step> scenarioSteps(StackId stackId, String scenario, StepOperations ops) {
        StepsProvider steps = scenarios(stackId, ops.properties()).get(scenario);
        if (steps == null) {
            throw new IllegalArgumentException(String.format("Stack '%s' has no scenario '%s'", stackId, scenario));
        }
        return admittingCaller(stackId, steps.stepsUsing(ops), ops);
    }

    /**
     * The steps of a scenario, with, if some call Polaris from this machine through its domain name, which its ingress may restrict,
     * the steps admitting this machine to the Polaris of the stack, restricting it again at the end, even if a step fails, as for the
     * setup. Through a port-forward to its pod, there is nothing to admit, and a stack without Polaris has no ingress to restrict.
     * Only the Polaris of the stack is admitted, ie in the cluster that kubectl points at: a scenario calling that of another cloud
     * too, eg {@code external-azure}, needs this machine admitted to it, eg with {@code kube-polaris-whitelist}.
     */
    List<Step> admittingCaller(StackId stackId, List<Step> steps, StepOperations ops) {
        if (ops.polarisViaPortForward() || steps.stream().noneMatch(Step::isCallingPolaris) || !hasPolaris(stackId, ops.properties())) {
            return steps;
        }
        Step restrictPolaris = ops.whitelistPolaris(stackId.cloud(), false);
        List<Step> admitting = new ArrayList<>();
        admitting.add(ops.whitelistPolaris(stackId.cloud(), true).withCleanup(restrictPolaris));
        admitting.addAll(steps);
        admitting.add(restrictPolaris);
        return admitting;
    }

    /** @return whether the stack deploys Polaris */
    public static boolean hasPolaris(StackId stackId, AfonPropertyProvider properties) {
        return StackDefinitions.get(stackId).componentsFor(properties).stream().anyMatch(PolarisComponent.class::isInstance);
    }

    /**
     * @return the step checking the databases that the components use have their host set in the active config, which
     * is run before the stack is deleted or deployed, or empty if they use none
     */
    private Optional<Step> checkDatabases(StackId stackId, List<StackComponent> components, StepOperations ops) {
        Map<String, ComponentPlan.Database> databases = new LinkedHashMap<>();
        for (StackComponent component : components) {
            for (ComponentPlan.Database database : registry.of(component).databases(stackId.cloud(), ops.properties())) {
                databases.putIfAbsent(database.key(), database);
            }
        }
        return databases.isEmpty() ? Optional.empty()
                                   : Optional.of(ops.checkDatabasesConfigured(stackId, List.copyOf(databases.values())));
    }

    private List<Step> deleteSteps(StackId stackId, List<StackComponent> components, StepOperations ops) {
        StackFilter filter = new StackFilter(
            String.format("stack %s and the legacy stack", stackId),
            name -> name.equals(stackId.toString()) || name.equals(stackId.cloud().toString()));
        List<Step> steps = new ArrayList<>();
        steps.add(ops.checkLogin(stackId.cloud()));
        checkDatabases(stackId, components, ops).ifPresent(steps::add);
        steps.add(ops.deleteStacksIn(stackId, String.format("delete_%s_stack", stepName(stackId)), filter));
        steps.add(ops.deleteComplete(stackId));
        return steps;
    }

    // The steps are created in the order they run, as StepOperations logs as it creates them.
    private List<Step> deploySteps(StackId stackId, List<StackComponent> components, StepOperations ops, boolean replace,
                                   boolean setup) {
        AfonCloud cloud = stackId.cloud();
        List<Step> steps = new ArrayList<>();
        steps.add(ops.checkLogin(cloud));
        // before deleting the stacks it conflicts with, as it needs them as much as deploying does
        checkDatabases(stackId, components, ops).ifPresent(steps::add);
        // before deleting anything too, as without a cached cert the deploy asks Let's Encrypt for one, which it allows only so often
        steps.add(ops.checkCerts(stackId));
        steps.add(deleteConflicting(stackId, ops, replace));
        // the KeyCloak the stack uses is another stack's, if it has none of its own: it must answer
        if (components.stream().noneMatch(KeycloakComponent.class::isInstance)) {
            steps.add(ops.checkKeyCloakAnswers(cloud));
        }
        boolean hasPolaris = components.stream().anyMatch(PolarisComponent.class::isInstance);
        if (hasPolaris && cloud == AfonCloud.AZURE && AzureWorkloadIdentity.isEnabled(ops.properties())) {
            // Polaris gets its token from the federated credential of the app, which trusts the issuer of the cluster, so needs it to exist:
            // so the cluster is deployed first, then the app is given the credential, by the deployer, which fails fast if it may not, and the rest, which has
            // Polaris, is deployed once it has it, see AzureWorkloadIdentity
            steps.add(ops.deployCluster(stackId));
            steps.add(ops.ensureFederatedCredential(stackId));
            steps.add(ops.deployStackAfterCluster(stackId));
        } else {
            steps.add(ops.deployStack(stackId));
        }
        steps.add(wait(components, ops, cloud));
        steps.add(ops.deployComplete(stackId));
        // however Polaris was reached, it ends restricted to the configured CIDRs and the cluster's own addresses, without this machine
        Step restrictPolaris = hasPolaris ? ops.whitelistPolaris(cloud, false) : null;
        if (setup) {
            // Polaris is called from this machine, through its public domain name, which its ingress may restrict: admit it
            // until the end, which is restricted again even if a step fails, as if by a finally. Through a port-forward to its
            // pod, there is nothing to admit.
            if (hasPolaris && !ops.polarisViaPortForward()) {
                steps.add(ops.whitelistPolaris(cloud, true).withCleanup(restrictPolaris));
            }
            // once this machine is admitted, if it needs to be, and before the setup calls Polaris
            if (hasPolaris) {
                steps.add(ops.waitForPolarisToAnswer(cloud));
            }
            // in the order of the components, the first to ask for a step runs it
            Map<String, Step> setupSteps = new LinkedHashMap<>();
            for (StackComponent component : components) {
                for (Step step : registry.of(component).setupSteps(ops, cloud)) {
                    setupSteps.putIfAbsent(step.getName(), step);
                }
            }
            steps.addAll(setupSteps.values());
            steps.add(ops.setupComplete(stackId));
        }
        if (hasPolaris) {
            steps.add(restrictPolaris);
        }
        return steps;
    }

    /**
     * @return the public domain names the stack serves, ie those of its components, and the OIDC one, which may be another stack's: not
     * those of components it does not deploy, whose records do not exist
     */
    private List<String> domainsOf(List<StackComponent> components, AfonCloud cloud, AfonPropertyProvider properties) {
        List<String> domains = new ArrayList<>();
        domains.add(properties.getOidcDomainName(cloud));
        components.forEach(component -> registry.of(component).domains(cloud, properties)
                                                .forEach(property -> domains.add(properties.getValue(property, ""))));
        return domains.stream().filter(domain -> domain != null && !domain.isBlank()).distinct().toList();
    }

    /**
     * The step waiting for what the components of the stack expose: the union of what each needs.
     */
    private Step wait(List<StackComponent> components, StepOperations ops, AfonCloud cloud) {
        Set<Endpoint> endpoints = EnumSet.noneOf(Endpoint.class);
        components.forEach(component -> endpoints.addAll(registry.of(component).waitsFor()));
        if (endpoints.contains(Endpoint.POLARIS)) {
            return ops.waitForPolarisAndKeycloakIn(cloud, domainsOf(components, cloud, ops.properties()));
        }
        return ops.waitForKeyCloak(cloud);
    }

    /**
     * The step deleting the stacks conflicting with the stack, before deploying it, which, unless replacing them, fails
     * if any is another stack than itself.
     */
    private Step deleteConflicting(StackId stackId, StepOperations ops, boolean replace) {
        AfonPropertyProvider properties = ops.properties();
        StackFilter filter = new StackFilter(
            "stacks conflicting with " + stackId,
            name -> conflicts(stackId, name, properties),
            name -> replace ? null : refusal(stackId, name, properties),
            stackId);
        return ops.deleteStacksIn(stackId, "delete_stacks_conflicting_with_" + stepName(stackId), filter);
    }

    /**
     * @return why the conflicting stack named as given must not be deleted without replacing it, when deploying the
     * stack, eg "stack <stack-id> is running and already holds the Polaris domain name emryspolaris.click (AWS_POLARIS_DOMAIN_NAME)",
     * and how to delete it instead, or {@code null} if it may be, ie it is the stack itself, or holds nothing in common with it
     */
    StackFilter.Refusal refusal(StackId stackId, String stackName, AfonPropertyProvider properties) {
        if (stackName.equals(stackId.toString())) {
            return null;
        }
        if (stackName.equals(stackId.cloud().toString())) {
            // deleting any stack of the cloud deletes the legacy stack too
            return new StackFilter.Refusal(String.format(
                "the legacy stack %s, deployed before each stack had its own tofu state, may be any stack", stackName),
                deleteCommand(stackId.toString()));
        }
        StackId other = StackId.parse(stackName);
        if (StackDefinitions.find(other).isEmpty()) {
            return new StackFilter.Refusal(String.format("stack %s is running, whose resources are unknown", stackName), null);
        }
        Set<AfonProperty> shared = heldResources(stackId, properties);
        shared.retainAll(heldResources(other, properties));
        if (shared.isEmpty()) {
            return null; // nothing in common, so no reason to keep it
        }
        // what the other stack deploys at each domain name it holds
        Map<AfonProperty, String> deployed = new LinkedHashMap<>();
        for (StackComponent component : StackDefinitions.get(other).componentsFor(properties)) {
            ComponentPlan componentSteps = registry.of(component);
            componentSteps.domains(other.cloud(), properties).forEach(domain -> deployed.put(domain, componentSteps.label()));
        }
        List<String> deploys = new ArrayList<>();
        List<String> holds = new ArrayList<>();
        for (AfonProperty resource : shared) {
            String held = String.format("%s (%s)", properties.getValue(resource, ""), resource.getName());
            if (deployed.containsKey(resource)) {
                deploys.add(deployed.get(resource) + " at " + held);
            } else {
                holds.add("the pinned egress IP " + held);
            }
        }
        StringBuilder reason = new StringBuilder("stack " + stackName + " is running and already ");
        if (!deploys.isEmpty()) {
            reason.append("deploys ").append(String.join(" and ", deploys));
        }
        if (!holds.isEmpty()) {
            reason.append(deploys.isEmpty() ? "holds " : ", and holds ").append(String.join(" and ", holds));
        }
        return new StackFilter.Refusal(reason.toString(), deleteCommand(stackName));
    }

    private static String deleteCommand(String stackId) {
        return "afon-cli.sh manage-stack delete " + stackId;
    }

    /**
     * @return whether the stack deployed from a stack dir or tofu state named as given, conflicts with
     * the stack, ie it is the same stack, or they hold a common exclusive resource.  The legacy stack, named as the cloud,
     * eg {@code aws}, and a stack that is not defined, may hold any resource, so conflict with every stack.
     */
    public boolean conflicts(StackId stackId, String stackName, AfonPropertyProvider properties) {
        if (stackName.equals(stackId.cloud().toString())) {
            return true;
        }
        StackId other = StackId.parse(stackName);
        if (other.equals(stackId) || StackDefinitions.find(other).isEmpty()) {
            return true;
        }
        Set<AfonProperty> shared = heldResources(stackId, properties);
        shared.retainAll(heldResources(other, properties));
        return !shared.isEmpty();
    }

    /**
     * @return the exclusive resources the stack holds: those of its components, eg the domain name of its Polaris, and the
     * pinned egress IP, eg {@code AWS_EGRESS_IP}, if it pins it, which a stack deployed by a project always does, ie the ones that
     * are configured, as a stack without a pinned egress IP gets its own
     */
    public Set<AfonProperty> heldResources(StackId stackId, AfonPropertyProvider properties) {
        StackDefinition definition = StackDefinitions.get(stackId);
        Set<AfonProperty> resources = new TreeSet<>();
        for (StackComponent component : definition.componentsFor(properties)) {
            resources.addAll(registry.of(component).domains(stackId.cloud(), properties));
        }
        if (definition.pinsEgressIp(properties)) {
            // the clouds that can pin it have the property, eg AWS_EGRESS_IP, the others none
            AfonCloudProperty.EGRESS_IP.forCloud(stackId.cloud()).ifPresent(resources::add);
        }
        resources.removeIf(resource -> properties.getValue(resource, "").isBlank());
        return resources;
    }

    private static String stepName(StackId stackId) {
        return stackId.toString().replace('-', '_');
    }
}
