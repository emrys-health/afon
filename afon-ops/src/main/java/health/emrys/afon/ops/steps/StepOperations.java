package health.emrys.afon.ops.steps;

import health.emrys.afon.ops.plan.ComponentPlan;
import health.emrys.afon.ops.scripts.ProcessLogLevels;
import health.emrys.afon.cdk.CloudStackValidator;
import health.emrys.afon.cdk.StackDefinition;
import health.emrys.afon.cdk.StackDefinitions;
import health.emrys.afon.config.AfonCloudProperty;
import health.emrys.afon.config.*;
import health.emrys.afon.ops.snowflake.SnowflakeStatements;
import health.emrys.afon.ops.spark.SparkRunner;
import health.emrys.afon.ops.spark.SparkTestReader;
import health.emrys.afon.ops.spark.SparkTestWriter;
import health.emrys.afon.security.keycloak.KeyCloakConfigurer;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;

import static health.emrys.afon.config.ConfigUtils.tfStatePath;
import static health.emrys.afon.config.AfonCloud.*;
import static health.emrys.afon.config.AfonProperty.*;
import static health.emrys.afon.config.DurationUtils.formatDuration;
import static health.emrys.afon.config.DurationUtils.parseDuration;
import static java.lang.String.format;

public class StepOperations {

    /** The label of the Polaris pods, and the port that they listen on, see PolarisConfig */
    public static final String POLARIS_POD_LABEL = "app=polaris";
    public static final int    POLARIS_PORT      = 8181;

    private static final Logger logger = org.slf4j.LoggerFactory.getLogger(StepOperations.class);

    private final StepActions actions;

    private final AfonPropertyProvider properties;
    private final AfonUserProvider users;
    private final AfonCatalogs afonCatalogs;
    private final String polarisNamespace;
    private final String polarisNamespaceExternal;
    private final String polarisTableName;
    /**
     * The durations of the delete and deploy operations, by the stack they are for, or
     * {@code <cloud>-all} for deleting every stack of the cloud.
     */
    private final Map<StackId, Duration> deleteDurations = new TreeMap<>();
    private final Map<StackId, Duration> deployDurations = new TreeMap<>();

    public StepOperations(StepActions actions, AfonPropertyProvider properties, AfonUserProvider users) {
        this.actions = actions;
        this.properties = properties;
        this.users = users;
        this.polarisNamespace = properties.getValue(POLARIS_NAMESPACE);
        this.polarisNamespaceExternal = properties.getValue(POLARIS_NAMESPACE_EXTERNAL);
        this.polarisTableName = properties.getValue(POLARIS_TABLE_NAME);
        this.afonCatalogs = new AfonCatalogs(properties);
    }

    public AfonCatalogs afonCatalogs() {
        return afonCatalogs;
    }

    /**
     * Deletes every stack in the cloud, each having its own stack dir and tofu state.
     */
    @NonNull
    public Step deleteStackIn(final AfonCloud cloud) {
        StackId all = StackId.all(cloud);
        return deleteStacksIn(all, format("delete_%s_stack", stepName(all)), StackFilter.ALL);
    }

    /**
     * Deletes the stacks in the cloud of the stack selected by the filter, eg those conflicting with the stack to deploy.
     *
     * @param stackId the stack the stacks are deleted for, eg the stack to deploy, or {@code <cloud>-all}
     */
    @NonNull
    public Step deleteStacksIn(final StackId stackId, String stepName, StackFilter filter) {
        AfonCloud cloud = stackId.cloud();
        logger.info(format("Deleting %s in cloud %s", filter.description(), cloud));
        return new Step(stepName,
                format("delete %s in %s", filter.description(), cloud),
                () -> timed(deleteDurations, stackId, () -> actions.deleteStacksIn(
                    cloud, filter, tofuOutput(), this::validatePlanBeforeDeleting, this::afterDeleting)));
    }

    /**
     * @return the config the steps are created with, eg which exclusive resources the stacks hold
     */
    public AfonPropertyProvider properties() {
        return properties;
    }

    /**
     * Checks that the CLI of the cloud is logged in, as the first step of an operation on its stacks, so that it fails in about a
     * second, saying how to log in, rather than partway through a deploy or a destroy.  It checks for valid credentials, not permissions.
     */
    public Step checkLogin(AfonCloud cloud) {
        return new Step(format("check_%s_login", cloud.toString().toLowerCase()),
                format("check logged in to %s", cloud),
                () -> actions.checkLogin(cloud));
    }

    /**
     * Checks that the databases the components of the stack use are configured, ie their host is set in the config, before the stack is
     * deleted or deployed, so that it fails in seconds, naming the property to set, rather than partway through.  It does not connect
     * to them, as they only admit the addresses of the stack, so cannot be reached from here.
     *
     * @param stackId the stack whose components use them, or {@code <cloud>-all}
     */
    public Step checkDatabasesConfigured(StackId stackId, List<ComponentPlan.Database> databases) {
        return new Step(format("check_%s_databases_configured", stackId.toString().replace('-', '_')),
                format("check the databases of %s are configured: %s", stackId,
                       databases.stream().map(d -> d.component() + " (" + d.property() + ")").collect(Collectors.joining(", "))),
                () -> actions.checkDatabasesConfigured(databases));
    }

    /** Checks that the certs of the domain names that the stack serves are available, see {@code <cloud>-issue-cert --check}. */
    public Step checkCerts(StackId stackId) {
        return new Step(format("check_%s_certs", stackId.toString().replace('-', '_')),
                format("check the certs of the domain names of %s are available", stackId),
                () -> actions.checkCerts(stackId, Boolean.parseBoolean(properties.getValue(CERTS_UNCACHED_ALLOWED, "").trim())));
    }

    /**
     * Checks that the KeyCloak server at the OIDC domain name of the cloud, deployed by another stack,
     * answers, so that a stack using it fails fast rather than when Polaris cannot discover it.
     * It asks for the discovery document of the {@code master} realm, as it always exists, unlike the Polaris realm,
     * which the setup steps create.
     *
     * @param cloud the cloud of the stack using the KeyCloak, whose identity stack the failure says to set up, or
     *              that of another cloud if it has none
     */
    public Step checkKeyCloakAnswers(AfonCloud cloud) {
        AfonProperty domainProperty = properties.getOidcDomainProperty(cloud);
        String url = KeyCloakConfigurer.urlFor(properties.getValue(domainProperty), "https")
                     + "/realms/master/.well-known/openid-configuration";
        return new Step("check_keycloak_answers",
                format("check KeyCloak answers at %s", url),
                () -> actions.checkAnswers(url, "Deploy the KeyCloak stack at " + domainProperty.getName() + " first"
                                                + setupCommandFor(identityStackFor(cloud))));
    }

    /**
     * @return the stack of the cloud with the identity role, if it has one, else the first one defined of the clouds, which any
     * cloud's stacks can use, or empty if there is none
     */
    private static Optional<StackId> identityStackFor(AfonCloud cloud) {
        return StackDefinitions.withRole(cloud, StackRole.IDENTITY)
                               .or(() -> StackDefinitions.all().stream().filter(d -> d.role() == StackRole.IDENTITY).findFirst())
                               .map(StackDefinition::id);
    }

    private static String setupCommandFor(Optional<StackId> stack) {
        return stack.map(id -> ", eg: afon-cli.sh manage-stack setup " + id).orElse("");
    }

    /**
     * Checks that the Polaris of the cloud answers, ie that its stack is set up, as a Polaris that needs authentication answers
     * a call without it with 401.  It asks for the config of the catalog API, which it answers before any catalog exists.
     */
    public Step checkPolarisAnswers(AfonCloud cloud) {
        String url = "https://" + properties.getCloudValue(cloud, AfonCloudProperty.POLARIS_DOMAIN_NAME) + "/api/catalog/v1/config";
        Optional<StackId> data = StackDefinitions.withRole(cloud, StackRole.DATA).map(StackDefinition::id);
        return new Step(format("check_polaris_answers_for_cloud_%s", cloud),
                format("check Polaris answers at %s", url),
                () -> actions.checkAnswers(url,
                    format("Set up the %s Polaris stack first", cloud) + setupCommandFor(data),
                    Set.of(200, 401, 403)));
    }

    /**
     * Starts the stack, after synthesising its plan from the config these operations were created with.
     */
    private void startStack(StackId stackId) throws Exception {
        timed(deployDurations, stackId, () -> {
            actions.synthesiseStack(stackId, properties, users);
            try {
                explainingFailedDatabaseChecks(stackId, () -> actions.startStack(stackId, tofuOutput()));
            } finally {
                // also after a failed or partial apply, as that is when the state is most needed
                if (storeEnabled()) {
                    actions.pushStateToStore(stackId);
                }
            }
        });
    }

    /**
     * Runs the apply of the stack, and if it fails on database checks, fails saying which database the cluster cannot reach, and
     * what to do.  It fails with that alone: the output of tofu, which is the message of its failure, was shown as it ran, and
     * repeating it, as the message or the cause, would bury the explanation.
     */
    private void explainingFailedDatabaseChecks(StackId stackId, ThrowableRunnable apply) throws Exception {
        try {
            apply.run();
        } catch (Exception e) {
            String explanation = actions.explainFailedDatabaseChecks(e.getMessage(), stackId, properties);
            if (explanation.isEmpty()) {
                throw e;
            }
            throw new IllegalStateException(explanation);
        }
    }

    /**
     * Deletes the stored state of the stack, if it is stored, after the stack was deleted.
     */
    private void afterDeleting(StackId stackId) {
        if (storeEnabled()) {
            actions.deleteStateFromStore(stackId);
        }
    }

    /**
     * @return whether the state of a stack is stored after a deploy and deleted after a delete, see {@link AfonProperty#CDKTF_STORE_ENABLED}
     */
    private boolean storeEnabled() {
        return Boolean.parseBoolean(properties.getValue(CDKTF_STORE_ENABLED, "false"));
    }

    /**
     * Validates the plan of a deployed stack from the current config, so that {@code tofu destroy} doesn't
     * run on the plan left by the last deploy or validation, which can be stale, eg after a change of config.
     * It also fails early, before anything is destroyed, if the stack no
     * longer validates, eg because of a missing property.  Does nothing if the stack is not deployed, ie has no
     * tofu state, or has no definition, as the legacy stacks.
     * @throws IllegalStateException if the stack fails to synthesise
     */
    void validatePlanBeforeDeleting(StackId stackId) {
        validatePlanBeforeDeleting(stackId, Path.of(tfStatePath(stackId)));
    }

    void validatePlanBeforeDeleting(StackId stackId, Path tfState) {
        if (!Files.exists(tfState)) {
            return;
        }
        if (new CloudStackValidator().resolve(stackId.toString()) == null) {
            logger.info("No definition of stack {}, so not validating it before deleting it", stackId);
            return;
        }
        logger.info("Validating stack {} again before deleting it, so that its plan is current", stackId);
        try {
            actions.synthesiseStack(stackId, properties, users);
        } catch (Exception cause) {
            throw new IllegalStateException(String.format(
                "Cannot delete stack %s, as it failed to validate against the current config: %s%n"
                + "Fix the config, as validated with 'afon-cli.sh validate-stack %s', and run again.",
                stackId, cause.getMessage(), stackId), cause);
        }
    }

    /**
     * Deploys the stack.  Applies to any {@link StackId} defined in {@link health.emrys.afon.cdk.StackDefinitions}.
     */
    public Step deployStack(StackId stackId) {
        logger.info(format("Deploying stack %s", stackId));
        return new Step(format("deploy_%s_stack", stepName(stackId)),
                format("deploy stack %s", stackId),
                () -> startStack(stackId));
    }

    /**
     * Deploys only the cluster of the stack, after synthesising its plan, as the first of the steps deploying the stack when something that
     * needs the cluster must be done before the rest of it, see {@link #ensureFederatedCredential} and {@link #deployStackAfterCluster}.
     */
    public Step deployCluster(StackId stackId) {
        return new Step(format("deploy_%s_cluster", stepName(stackId)),
                format("deploy only the cluster of stack %s", stackId),
                () -> timed(deployDurations, stackId, () -> {
                    actions.synthesiseStack(stackId, properties, users);
                    try {
                        actions.startCluster(stackId, tofuOutput());
                    } finally {
                        if (storeEnabled()) {
                            actions.pushStateToStore(stackId);
                        }
                    }
                }));
    }

    /**
     * Gives the app of Azure the federated credential of the cluster of the stack, after the cluster is deployed, as the credential trusts the issuer of the
     * cluster, which exists only once it does, and Polaris, deployed next, needs it to get a token.  The deployer must be allowed to change the app
     * registration, so that the build does not change hands: if not, the step fails, saying why, before the rest, which has Polaris, is deployed.
     */
    public Step ensureFederatedCredential(StackId stackId) {
        return new Step(format("ensure_federated_credential_%s", stepName(stackId)),
                format("give the app the federated credential of the cluster of stack %s", stackId),
                () -> actions.ensureFederatedCredential(stackId));
    }

    /**
     * Deploys the rest of the stack, after {@link #deployCluster}, whose plan it uses.  It is named as {@link #deployStack}, which it takes the place of.
     */
    public Step deployStackAfterCluster(StackId stackId) {
        return new Step(format("deploy_%s_stack", stepName(stackId)),
                format("deploy stack %s", stackId),
                () -> timed(deployDurations, stackId, () -> {
                    try {
                        explainingFailedDatabaseChecks(stackId, () -> actions.startStackAfterCluster(stackId, tofuOutput()));
                    } finally {
                        if (storeEnabled()) {
                            actions.pushStateToStore(stackId);
                        }
                    }
                }));
    }

    /**
     * Runs the operation, recording its elapsed time for the stack, so that it can be reported
     * by the *Complete steps.
     */
    private static void timed(Map<StackId, Duration> durations, StackId stackId, ThrowableRunnable operation) throws Exception {
        long start = System.nanoTime();
        try {
            operation.run();
        } finally {
            durations.put(stackId, Duration.ofNanos(System.nanoTime() - start));
        }
    }

    /**
     * Describes the recorded durations of the delete and deploy operations for the stack,
     * e.g. {@code " (delete: 3m12s, deploy: 25m4s)"}, or empty if none recorded.  The delete is the one for the
     * stack, else the one deleting every stack of its cloud, eg before deploying it.
     */
    private String elapsed(StackId stackId) {
        List<String> parts = new ArrayList<>();
        Duration delete = deleteDurations.getOrDefault(stackId, deleteDurations.get(StackId.all(stackId.cloud())));
        if (delete != null) {
            parts.add("delete: " + formatDuration(delete.toMillis()));
        }
        if (deployDurations.containsKey(stackId)) {
            parts.add("deploy: " + formatDuration(deployDurations.get(stackId).toMillis()));
        }
        return parts.isEmpty() ? "" : format(" (%s)", String.join(", ", parts));
    }

    /**
     * @return the stack id as used in step names, eg {@code <cloud>_<stack_type>} for {@code <stack-id>}
     */
    static String stepName(StackId stackId) {
        return stackId.toString().replace('-', '_');
    }

    /**
     * @param domains the public domain names the stack serves, which the cluster is waited for to reach
     */
    public Step waitForPolarisAndKeycloakIn(AfonCloud cloud, List<String> domains) {
        return Step.sequence(format("wait_on_polaris_and_keycloak_for_cloud_%s", cloud),
                format("wait on DNS for Polaris and KeyCloak, for Polaris to reach KeyCloak, and for the cluster to reach its own domains, for cloud `%s`", cloud),
                waitForPolaris(cloud), waitForKeyCloak(cloud),
                actions.createRealm(cloud, properties),
                actions.waitOnPolarisUsingOidc(cloud, properties, dnsWaitTimeout(), KEYCLOAK_POLL_MILLIS),
                actions.waitOnClusterReachingDomains(cloud, properties, domains, dnsWaitTimeout()));
    }

    private static final int  POLARIS_CONSECUTIVE_ANSWERS = 5;
    private static final long POLARIS_POLL_MILLIS         = 3_000;

    /**
     * Waits until Polaris keeps answering through the access path that {@link #callingPolaris} steps use, see
     * {@link StepActions#waitOnPolarisAnswering}, to run before the first of them: a Polaris that was just deployed may not be
     * ready, which fails them eg with {@code Connection reset}.
     */
    public Step waitForPolarisToAnswer(AfonCloud cloud) {
        return actions.waitOnPolarisAnswering(cloud, properties, polarisViaPortForward(), POLARIS_CONSECUTIVE_ANSWERS,
                                              dnsWaitTimeout(), POLARIS_POLL_MILLIS);
    }

    private Step waitForPolaris(AfonCloud cloud) {
        long timeout = dnsWaitTimeout();
        switch (cloud) {
            case AWS:
                return actions.waitOnDNS(properties.getValue(AWS_POLARIS_DOMAIN_NAME), timeout);
            case AZURE:
                return actions.waitOnDNS(properties.getValue(AZURE_POLARIS_DOMAIN_NAME), timeout);
            case GCP:
                return actions.waitOnDNS(properties.getValue(GCP_POLARIS_DOMAIN_NAME), timeout);
            default:
                throw new RuntimeException("Unsupported cloud " + cloud);
        }
    }

    /**
     * Waits for the KeyCloak's DNS record, then for it to serve, ie answer the discovery document of its {@code master}
     * realm: it is deployed without waiting for its pod to be ready, which takes minutes, and what follows, eg configuring the
     * OIDC users, needs it up.
     *
     * @param cloud the cloud of the KeyCloak, whose OIDC domain name it waits for
     */
    public Step waitForKeyCloak(AfonCloud cloud) {
        long timeout = dnsWaitTimeout();
        String domainName = properties.getOidcDomainName(cloud);
        Step dns = actions.waitOnDNS(domainName, timeout);
        String url = KeyCloakConfigurer.urlFor(domainName, "https")
                + "/realms/master/.well-known/openid-configuration";
        Step answers = actions.waitOnAnswer(url, timeout, KEYCLOAK_POLL_MILLIS);
        return Step.sequence(dns.getName(), dns.getDescription() + ", then for it to answer", dns, answers);
    }

    private static final long KEYCLOAK_POLL_MILLIS = 5_000;

    private long dnsWaitTimeout() {
        String defaultValue = "20m";
        String value = properties.getValue(DNS_WAIT_TIMEOUT, defaultValue);
        if ( value.isBlank() ){ // allow for blank value
            value = defaultValue;
        }
        return parseDuration(value).toMillis();
    }

    /**
     * Resolves the stream to which the tofu output is written from {@link AfonProperty#TOFU_OUTPUT}:
     * "logger" (the default, also when blank) to leave it only to the {@code ch.vorburger.exec.ManagedProcess}
     * logger, which always logs it, or "console" to also write it to {@code System.out}, unless the console already logs it, ie unless the
     * console logging level is INFO or below, see {@link ProcessLogLevels#consoleLogsOutput()}: each line would then show twice.
     */
    OutputStream tofuOutput() {
        String defaultValue = "logger";
        String value = properties.getValue(TOFU_OUTPUT, defaultValue);
        if ( value.isBlank() ){ // allow for blank value
            value = defaultValue;
        }
        switch (value.trim().toLowerCase()) {
            case "console":
                return ProcessLogLevels.consoleLogsOutput() ? OutputStream.nullOutputStream() : System.out;
            case "logger":
                return OutputStream.nullOutputStream();
            default:
                throw new IllegalArgumentException(format(
                    "Unsupported %s value '%s', must be one of 'console' or 'logger'", TOFU_OUTPUT, value));
        }
    }

    public Step createAllCatalogsFor(AfonCloud cloud) {
        return callingPolaris(cloud, format("create_all_catalogs_for_cloud_%s", cloud),
                format("create all Polaris catalogs for cloud `%s`", cloud),
                endpoint -> actions.createAllCatalogsFor(cloud, endpoint));
    }

    /**
     * A step calling Polaris from this machine, ie not from the cluster, which the ingress may restrict: the action is given the
     * endpoint of a port-forward to a Polaris pod if {@link AfonProperty#POLARIS_ACCESS} says so, else {@code null}, for the public
     * domain name.
     */
    private Step callingPolaris(AfonCloud cloud, String name, String description, StepActions.PortForwardCall action) {
        return new Step(name, description, () -> {
            if (polarisViaPortForward()) {
                actions.withPortForward(cloud, properties, POLARIS_POD_LABEL, POLARIS_PORT, action);
            } else {
                action.run(null);
            }
        }).callingPolaris();
    }

    /**
     * Whether the steps reach Polaris through a tunnel to its pod, as {@link AfonProperty#POLARIS_ACCESS} says, instead of through
     * its public domain name.
     */
    public boolean polarisViaPortForward() {
        String access = properties.getValue(POLARIS_ACCESS, "port-forward");
        if (access == null || access.isBlank() || access.equalsIgnoreCase("port-forward")) {
            return true;
        }
        if (access.equalsIgnoreCase("https")) {
            return false;
        }
        throw new IllegalArgumentException(format("%s should be 'https' or 'port-forward', not '%s'", POLARIS_ACCESS, access));
    }

    /**
     * Configures the realm, clients, users and MFA through the KeyCloak admin API, which its ingress may not admit this machine to:
     * through a port-forward to the KeyCloak pod of the cluster, or through its public domain name if KeyCloak is another stack's.
     */
    public Step configureOidcUsersFor(AfonCloud cloud) {
        return new Step(format("configure_oidc_users_for_cloud_%s", cloud),
                format("configure OIDC users for cloud `%s`", cloud),
                () -> actions.withKeyCloakTunnel(cloud, properties,
                                                 endpoint -> actions.configureOidcUsersFor(cloud, endpoint)));
    }

    /**
     * Registers the browser client that logins to the cloud's Jupyter go through in its KeyCloak, as {@link #configureOidcUsersFor} has
     * made the realm.  Only for a stack deploying Jupyter: the client is one per KeyCloak, whose redirect URIs it overwrites.
     */
    public Step configureJupyterClientFor(AfonCloud cloud) {
        return new Step(format("configure_jupyter_client_for_cloud_%s", cloud),
                format("configure the Jupyter browser client for cloud `%s`", cloud),
                () -> actions.withKeyCloakTunnel(cloud, properties,
                                                 endpoint -> actions.configureJupyterClientFor(cloud, endpoint)));
    }

    /**
     * Restricts the Polaris ingress of the cluster of the current kubectl context to the configured CIDRs and the cluster's own
     * addresses, as {@code kube-polaris-whitelist <cloud> set [--caller]} does, so that Polaris is always restricted, whether or not
     * the CIDRs are configured, unlike the deploy, which leaves it open if they are not.
     *
     * @param withCaller whether to admit this machine too, to run the Polaris steps of setup from it, which waits until Polaris
     *                   answers it; calling again without takes it off
     */
    public Step whitelistPolaris(AfonCloud cloud, boolean withCaller) {
        return new Step(
            format("whitelist_polaris_for_%s%s", cloud, withCaller ? "_with_caller" : ""),
            withCaller ? "Admit this machine, besides the configured CIDRs, to Polaris"
                       : "Restrict Polaris to the configured CIDRs and the cluster's own addresses",
            () -> actions.whitelistPolaris(cloud, withCaller, properties));
    }

    /**
     * Configures Polaris users on every catalog, for every user - must run after
     * {@link #createAllCatalogsFor} (the catalogs must exist) and after {@link #configureOidcUsersFor}
     * (once Polaris defers OAuth to KeyCloak, this authenticates as a KeyCloak confidential client
     * that only that step creates).
     */
    public Step configurePolarisUsersOnAllCatalogsFor(AfonCloud cloud) {
        // Not glue: it isn't created by createAllCatalogsFor, so there'd be no catalog to configure.
        Step[] steps = afonCatalogs.allExcluding("glue").stream()
            .map(catalog -> configurePolarisUsers(cloud, catalog))
            .toArray(Step[]::new);
        return Step.sequence(format("configure_polaris_users_on_all_catalogs_for_cloud_%s", cloud),
                format("configure Polaris users on all catalogs for cloud `%s`", cloud), steps);
    }

    private @NonNull Step configurePolarisUsers(AfonCloud cloud, AfonCatalog catalog) {
        return callingPolaris(cloud, format("configure_polaris_users_on_catalog_%s_for_cloud_%s", catalog, cloud),
                format("configure Polaris users on catalog `%s` for cloud `%s`", catalog, cloud),
                endpoint -> actions.configurePolarisUsersFor(cloud, catalog, endpoint));
    }

    public Step createExternalCatalogFor(AfonCloud cloud) {
        switch (cloud) {
            case AZURE:
                return createCatalogFor(AZURE, afonCatalogs.azureExternal());
            case AWS, GCP:
            default:
                throw new RuntimeException("Unsupported cloud " + cloud);
        }
    }

    private @NonNull Step createCatalogFor(AfonCloud cloud, AfonCatalog catalog) {
        return callingPolaris(cloud, format("create_catalog_%s_for_cloud_%s", catalog, cloud),
            format("create Polaris catalog `%s` for cloud `%s`", catalog, cloud),
            endpoint -> actions.createCatalogFor(cloud, catalog, endpoint));
    }

    private @NonNull Step deleteCatalogFor(AfonCloud cloud, AfonCatalog catalog) {
        return callingPolaris(cloud, format("delete_catalog_%s_for_cloud_%s", catalog, cloud),
                format("delete Polaris catalog `%s` for cloud `%s`", catalog, cloud),
                endpoint -> actions.deleteCatalogFor(cloud, catalog, endpoint));
    }

    public Step deleteExternalPolarisTableFor(AfonCloud cloud) {
        switch (cloud) {
            case AZURE:
                return deleteExternalPolarisTableFor(AZURE, afonCatalogs.azure());
            case AWS, GCP:
            default:
                throw new RuntimeException("Unsupported cloud " + cloud);
        }
    }

    public Step deleteAndRecreateAwsPolarisCatalogFor(AfonCloud cloud) {
        switch (cloud) {
            case AZURE:
                AfonCatalog azureCatalog = afonCatalogs.azure();
                return Step.sequence(format("recreate_catalog_%s_for_cloud_%s", azureCatalog, AWS),
                        format("recreate Polaris catalog `%s` for cloud `%s`", azureCatalog, AWS),
                        deleteCatalogFor(AWS, azureCatalog), createCatalogFor(AWS, azureCatalog));
            case AWS, GCP:
            default:
                throw new RuntimeException("Unsupported cloud " + cloud);
        }
    }

    private @NonNull Step deleteExternalPolarisTableFor(AfonCloud cloud, AfonCatalog catalog) {
        return deletePolarisTable(cloud, catalog, polarisNamespaceExternal, polarisTableName);
    }

    private @NonNull Step deletePolarisTable(AfonCloud cloud, AfonCatalog catalog, String namespace, String tableName) {
        return callingPolaris(cloud, format("delete_table_%s.%s.%s_for_cloud_%s", catalog, namespace, tableName, cloud),
                format("delete Polaris table `%s.%s.%s` for cloud `%s`", catalog, namespace, tableName, cloud),
                endpoint -> actions.deleteTableFor(cloud, catalog, namespace, tableName, endpoint));
    }

    /**
     * Spark writing the test table to the catalog of a cloud, through the Polaris of a cloud, which is that of the stack set up,
     * eg Spark through the Azure Polaris of the Azure stack writes to its own catalog, {@code azure}, while the scenarios of
     * Snowflake have the AWS one write to the catalogs of other clouds.  The Spark is the session of this process, not the
     * cluster's: the Polaris decides where it logs in and where it writes.
     *
     * @param polarisCloud the cloud of the Polaris Spark goes through, whose users are configured on the catalog first
     * @param catalogCloud the cloud whose catalog is written to
     */
    public Step runSparkWritingTo(AfonCloud polarisCloud, AfonCloud catalogCloud) {
        return configureUsersThenRunSpark("Spark writing table",
                polarisCloud, catalogOf(catalogCloud), polarisNamespaceExternal, polarisTableName, SparkTestWriter.class);
    }

    private AfonCatalog catalogOf(AfonCloud cloud) {
        switch (cloud) {
            case AWS:
                return afonCatalogs.aws();
            case AZURE:
                return afonCatalogs.azure();
            case GCP:
                return afonCatalogs.gcp();
            default:
                throw new RuntimeException("Unsupported cloud " + cloud);
        }
    }

    public @NonNull Step runAwsSparkDeferringToAzurePolarisHostingExternalCatalog() {
        AfonCloud cloud = AWS;
        AfonCatalog catalog = afonCatalogs.azureExternal();
        return configureUsersThenRunSpark(format("Spark defers to %s writing table", AZURE),
                cloud, catalog, polarisNamespaceExternal, polarisTableName, SparkTestWriter.class);
    }


    public @NonNull Step runAwsSparkReadingFrom(AfonCatalog catalog) {
        AfonCloud cloud = AWS;
        return configureUsersThenRunSpark("Spark reading table",
                cloud, catalog, polarisNamespace, polarisTableName, SparkTestReader.class);
    }

    private @NonNull Step configureUsersThenRunSpark(String description, AfonCloud cloud, AfonCatalog catalog, String namespace, String tableName, Class<? extends SparkRunner> sparkRunner) {
        Step spark = runSpark(description, cloud, catalog, namespace, tableName, sparkRunner);
        return Step.sequence(spark.getName(),
                "configure Polaris users then " + spark.getDescription(),
                configurePolarisUsers(cloud, catalog), spark);
    }

    private @NonNull Step runSpark(String description, AfonCloud cloud, AfonCatalog catalog, String namespace, String tableName, Class<? extends SparkRunner> sparkRunner) {
        // the Spark session is in-process, so it is this machine that calls Polaris
        return callingPolaris(cloud, format("%s_spark_talks_to_catalog_%s", cloud, catalog),
                format("%s `%s.%s.%s` on cloud `%s`", description, catalog, namespace, tableName, cloud),
                endpoint -> actions.runSpark(sparkRunner, cloud, catalog, namespace, tableName, endpoint));
    }

    public @NonNull Step snowflakeReadingViaAwsPolaris(AfonCatalog catalog) {
        return new Step(format("snowflake_reads_catalog_%s", catalog),
            format("Snowflake using AWS Polaris to read catalog %s", catalog),
            () -> {
                logger.warn("Calling Snowflake. Note that some of these statements can take a long time");
                actions.runSnowflakeSql(properties, SnowflakeStatements.readingViaAwsPolaris(catalog, properties));
            }
        );
    }

    public @NonNull Step snowflakeWritingTo(AfonCloud cloud) {
        switch (cloud) {
            case AZURE:
                return snowflakeWritingToAzure();
            case AWS, GCP:
            default:
                throw new RuntimeException("Unsupported cloud " + cloud);
        }
    }

    private Step snowflakeWritingToAzure() {
        return new Step("snowflake_writes_to_azure",
            "Snowflake writes sample data to Azure blob storage",
            () -> actions.runSnowflakeSql(properties, SnowflakeStatements.writingToAzure(properties)));
    }

    public @NonNull Step registerMostRecentSnowflakeTableInAws(AfonCloud cloud) {
        switch (cloud) {
            case AZURE:
                String glob = format(
                    "%s/%s*metadata.json",
                    polarisNamespace,
                    SnowflakeStatements.SNOWFLAKE_OUT_DIR);
                String json = actions.azureFirstFile(properties, glob, true); // firstFileInLatestDirectoryMatching(glob);
                return registerTableInAwsPolaris(afonCatalogs.azure(), polarisNamespace, polarisTableName, json);
            case AWS, GCP:
            default:
                throw new RuntimeException("Unsupported cloud " + cloud);
        }
    }

    private Step registerTableInAwsPolaris(AfonCatalog catalog, String namespace, String tableName, String metadata) {
        return callingPolaris(AWS, format("register_table_%s_in_aws_polaris", tableName),
                format("Register table `%s` in the AWS Polaris", tableName),
                endpoint -> actions.registerTable(AWS, catalog, namespace, tableName, metadata, endpoint));
    }

    /**
     * @param stackId the stack deleted, or {@code <cloud>-all} for every stack of the cloud
     */
    public Step deleteComplete(StackId stackId) {
        return new Step(format("delete_complete_for_%s", stepName(stackId)),
                format("Delete complete for stack %s", stackId),
                ()-> logger.info(format("Delete complete for stack %s%s", stackId, elapsed(stackId))));
    }

    public Step deployComplete(StackId stackId) {
        return new Step(format("deploy_complete_for_%s", stepName(stackId)),
                format("Deploy complete for stack %s", stackId),
                ()-> logger.info(format("Deploy complete for stack %s%s", stackId, elapsed(stackId))));
    }

    public Step setupComplete(StackId stackId) {
        return new Step(format("setup_complete_for_%s", stepName(stackId)),
                format("Setup complete for stack %s", stackId),
                ()-> logger.info(format("Setup complete for stack %s%s", stackId, elapsed(stackId))));
    }

}
