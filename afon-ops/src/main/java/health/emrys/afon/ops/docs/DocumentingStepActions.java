package health.emrys.afon.ops.docs;

import ch.vorburger.exec.ManagedProcessException;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonUserProvider;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.ConfigUtils;
import health.emrys.afon.config.StackId;
import health.emrys.afon.ops.plan.ComponentPlan;
import health.emrys.afon.ops.steps.DurationUtils;
import health.emrys.afon.ops.steps.StackFilter;
import health.emrys.afon.ops.synth.PlanGuards;
import health.emrys.afon.ops.steps.Step;
import health.emrys.afon.ops.steps.StepActions;
import org.jspecify.annotations.NonNull;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static health.emrys.afon.config.AfonProperty.AZURE_STORAGE_ACCOUNT;
import static health.emrys.afon.config.ConfigUtils.*;
import static java.lang.String.format;

public class DocumentingStepActions extends StepActions {

    private final PrintWriter out;

    private static final String OPS_PACKAGE = "health.emrys.afon.ops";
    private static final Pattern CAMEL_BOUNDARY = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])");

    /**
     * The {@code afon-cli.sh} command running the class, without its args, or {@code null} if it has none:
     * <ul>
     *   <li>an ops {@code *Main} class is run by its kebab-named command, eg {@code configure-users} for
     *       {@code ConfigureUsersMain};</li>
     * </ul>
     */
    public static String afonCliCommand(Class<?> clazz) {
        String simpleName = clazz.getSimpleName();
        if (clazz.getName().startsWith(OPS_PACKAGE + ".") && simpleName.endsWith("Main")) {
            return kebabCase(simpleName.substring(0, simpleName.length() - "Main".length()));
        }
        return null;
    }

    private static String kebabCase(String name) {
        return CAMEL_BOUNDARY.matcher(name).replaceAll("-").toLowerCase();
    }

    public static @NonNull String afonArgumentsToRun(Class clazz,
                                                     String[] args,
                                                     Properties overrides,
                                                     String command) {
        String argLine = "";
        if (args != null && args.length > 0) {
            argLine = format("%s", String.join(" ", args));
            if (!argLine.isEmpty()){
                argLine=format("--exec-args \"%s\"", argLine);
            }
        }
        String overridesArgLine = "";
        if (overrides != null && overrides.size() > 0) {
            overridesArgLine = overrides.entrySet().stream().map(x ->
                format("%s=%s ", x.getKey(), x.getValue())
                ).collect(Collectors.joining());
            if (!overridesArgLine.isEmpty()){
                overridesArgLine=format("--exec-envs \"%s\"", overridesArgLine);
            }
        }
        return format("-a %s --exec-class %s %s %s",
                      command, clazz.getName(), argLine, overridesArgLine);
    }

    public DocumentingStepActions(OutputStream out) {
        this.out = new PrintWriter(out);
        // documenting must not call the cloud: the guards look up the resources of the stack in it
        this.planGuards = new PlanGuards() {
            @Override
            public void checkNoneLeftBeforeDeploy(Path stackDir, Path tfState) {
            }

            @Override
            public void checkNoneLeftAfterDestroy(Path stackDir, Path tfState) {
            }
        };
    }

    /** Documenting does not run {@code az}, so it does not say who deploys. */
    @Override
    protected void logAzureDeployer() {
    }

    /**
     * Does not open a tunnel, but documents the call with a placeholder for the local port.
     */
    @Override
    protected void withPortForward(AfonCloud cloud, AfonPropertyProvider properties, String podLabel, int podPort,
                                   PortForwardCall call) throws Exception {
        call.run(format("localhost:<port of the port-forward to the pod %s>", podLabel));
    }

    /**
     * Does not open a tunnel, but documents the call with a placeholder for the local port.
     */
    @Override
    protected void withKeyCloakTunnel(AfonCloud cloud, AfonPropertyProvider properties, PortForwardCall call) throws Exception {
        call.run("localhost:<port of the port-forward to the KeyCloak pod>");
    }

    @Override
    protected void whitelistPolaris(AfonCloud cloud, boolean withCaller, AfonPropertyProvider properties) throws ManagedProcessException {
        run("afon-cli.sh", null, withCaller ? new String[]{"kube-polaris-whitelist", cloud.toString(), "set", "--caller"}
                                            : new String[]{"kube-polaris-whitelist", cloud.toString(), "set"});
    }

    @Override
    protected void synthesiseStack(StackId stackId, AfonPropertyProvider properties, AfonUserProvider users) throws Exception {
        run("afon-cli.sh", null, "validate-stack", stackId.toString());
    }

    /**
     * Documents the step, without running the script: documenting must go on to the steps after it.
     */
    @Override
    protected void ensureFederatedCredential(StackId stackId) {
        out.println(format("""
                   Give the app the federated credential of the cluster, which trusts its OIDC issuer, which exists only once the cluster has been deployed,
                   and which Polaris needs to get a token when it starts (see `AZURE_WORKLOAD_IDENTITY`).  The deployer must be allowed to change the app
                   registration, ie have the app registration role: if not, fail, saying why.
                   ```shell
                   afon-cli.sh azure-identity true %s
                   ```
                   """, stackId));
        out.flush();
    }

    /**
     * Documents the command storing the state, without running it: documenting must not run the script cdktf-store.
     */
    @Override
    protected void pushStateToStore(StackId stackId) {
        out.println("If the state store is enabled, store the tofu state and plan of the stack, also if the deploy failed:");
        document("afon-cli.sh", "cdktf-store", "push", STORE_TAG, stackId.toString(), "--force", "--cloud", cloudOf(stackId));
    }

    /**
     * Documents the command deleting the stored state, without running it: documenting must not run the script cdktf-store.
     */
    @Override
    protected void deleteStateFromStore(StackId stackId) {
        out.println("If the state store is enabled, delete the stored tofu state and plan of the stack:");
        document("afon-cli.sh", "cdktf-store", "delete", STORE_TAG, stackId.toString(), "--cloud", cloudOf(stackId));
    }

    /** Documents the command, as {@link #run} does, which never fails here as it runs nothing. */
    private void document(String command, String... args) {
        try {
            run(command, null, args);
        } catch (ManagedProcessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String cloudOf(StackId stackId) {
        return stackId.cloud().toString().toLowerCase();
    }

    @Override
    public void executeMainOf(Class mainClass, String[] args, Properties overrides) throws Exception {
        String cliCommand = afonCliCommand(mainClass);
        if (cliCommand != null && (overrides == null || overrides.isEmpty())) {
            run("afon-cli.sh", null, args == null ? new String[]{cliCommand} : concat(cliCommand, args));
            return;
        }
        // no afon-cli.sh command runs the class, eg a SparkRunner, or passes it system property overrides
        String fullArgs = afonArgumentsToRun(mainClass, args, overrides, "exec");
        run("./afon.sh", null, fullArgs);
    }

    private static String[] concat(String first, String[] rest) {
        String[] all = new String[rest.length + 1];
        all[0] = first;
        System.arraycopy(rest, 0, all, 1, rest.length);
        return all;
    }

    @Override
    public int run(String command, Path path, OutputStream stdOut, String... commands) throws ManagedProcessException {
        if (path != null) {
            out.println(format("In `%s` ", path));
        } else {
            out.println("In the top level directory ");
        }
        out.println(format("""
                   run
                   ```shell
                   %s %s
                   ```
                   """, command, String.join(" ", commands)));
        out.flush();
        return 0;
    }

    @Override
    public Step waitOnDNS(String domain, long timeout) {
        return new Step(stepNameWaitOn(domain), "Wait on DNS", () -> {
            out.println(format("""
                       Wait on DNS for domain until timeout of %s.
                       On a Unix system, running:
                       ```shell
                       dig A %s +short
                       ```
                       will show you the IP address when the DNS servers have updated.
                       """, DurationUtils.formatDuration(timeout), domain));
            out.flush();
        });
    }

    @Override
    public Step waitOnClusterReachingDomains(AfonCloud cloud, AfonPropertyProvider properties, List<String> domains, long timeout) {
        return new Step("wait_on_cluster_reaching_domains_for_cloud_" + cloud, "Wait until the cluster reaches its own domains", () -> {
            out.println(format("Wait until a pod in the cluster reaches the domains of KeyCloak, Polaris and Jupyter, until timeout of %s: "
                               + "a lookup of a domain made before its record existed may stay failed in the cluster for minutes.%n",
                               DurationUtils.formatDuration(timeout)));
            out.flush();
        });
    }

    @Override
    public Step waitOnPolarisUsingOidc(AfonCloud cloud, AfonPropertyProvider properties, long timeout, long pauseMs) {
        return new Step("wait_on_polaris_using_oidc_for_cloud_" + cloud, "Wait until Polaris reaches its OIDC server", () -> {
            out.println(format("Wait until Polaris answers a call with a fake token with a 401, not a 500 \"OIDC Server is not available\", until timeout of %s.%n",
                               DurationUtils.formatDuration(timeout)));
            out.flush();
        });
    }

    @Override
    public Step waitOnPolarisAnswering(AfonCloud cloud, AfonPropertyProvider properties, boolean viaPortForward,
                                       int consecutive, long timeout, long pauseMs) {
        return new Step("wait_on_polaris_answering_for_cloud_" + cloud, "Wait until Polaris keeps answering", () -> {
            out.println(format("Wait until Polaris, through %s, answers %d calls in a row with a fake token with a 401, until timeout of %s.%n",
                               viaPortForward ? "a port-forward to its pod" : "its domain name", consecutive,
                               DurationUtils.formatDuration(timeout)));
            out.flush();
        }).callingPolaris();
    }

    @Override
    public Step createRealm(AfonCloud cloud, AfonPropertyProvider properties) {
        return new Step("create_keycloak_realm",
                        "The realm is needed before Polaris calls it",
                        () -> {
            out.println("Create the realm for Polaris by calling the admin endpoint. ");
            out.flush();
                        });
    }

    @Override
    public Step waitOnAnswer(String url, long timeout, long pauseMs) {
        return new Step(stepNameWaitOnAnswer(url), "Wait until it answers", () -> {
            out.println(format("Wait until `%s` answers, until timeout of %s.%n", url, DurationUtils.formatDuration(timeout)));
            out.flush();
        });
    }

    @Override
    protected @NonNull Path stackDir(StackId stackId) throws IOException {
        Path stackDir = Path.of(ConfigUtils.stackDir(stackId));
        out.println(format("""
                   Stack dir `%s` for stack `%s`.
                   """, stackDir, stackId));
        out.flush();
        return stackDir;
    }

    /**
     * Documents a single stack, standing for each stack in the cloud selected by the filter.
     */
    @Override
    protected List<String> stackNamesIn(AfonCloud cloud, StackFilter filter) {
        out.println(format("""
                   For each of the %s in cloud `%s`, ie with a stack dir `%s/%s-<name>` or tofu state
                   `%s/terraform.%s-<name>.tfstate`, or the legacy stack dir `%s` or tofu state `%s`:
                   """, filter.description(), cloud, stacksDir(), cloud, ConfigUtils.afonCkdtf(), cloud,
                          legacyStackDir(cloud), legacyTfStatePath(cloud)));
        out.flush();
        return List.of(cloud + "-<name>");
    }

    @Override
    protected void checkClusterHealthy(StackId stackId) {
        out.println("""
                   Before `tofu destroy`, check that the cluster of a deployed stack can be acted on, ie that its API server answers and a node
                   is Ready: destroying what runs in it needs it to, and against one that cannot, tofu waits for ever.  If it cannot, the delete
                   fails at once, nothing is destroyed, and the message gives the cleanup command that does not depend on the cluster.
                   """);
        out.flush();
    }

    @Override
    protected void checkNothingLeft(Path stackDir, Path tfState) {
        out.println("""
                   After `tofu destroy`, check that the tofu state lists no resource that is still deployed, other than those that outlive
                   the stack: if it does, the state and the stack dir are not deleted, and the delete fails, naming them.
                   Then check, with the cloud CLI, that the cloud has none of the stack's cluster, network and identity, whatever the state says:
                   if it has, the delete fails in the same way.
                   """);
        out.flush();
    }

    @Override
    protected void checkNoRefusal(StackFilter filter, List<String> stackNames) {
        out.println(format("""
                   Unless run with `--replace`, fail if any of the %s must be kept, ie is another stack than the one
                   to deploy, before deleting any.
                   """, filter.description()));
        out.flush();
    }

    @Override
    protected void checkLogin(AfonCloud cloud) {
        out.println(format("""
                   Check that you are logged in to %s, eg with:
                   ```shell
                   %s
                   ```
                   If it fails: log in with %s, then rerun.
                   """, cloud, String.join(" ", loginCheck(cloud)), loginCommand(cloud)));
        out.flush();
    }

    @Override
    protected void checkAnswers(String url, String failure, Set<Integer> codes) {
        String expected = codes.size() == 1
                          ? "with " + codes.iterator().next()
                          : "with one of " + codes.stream().sorted().map(String::valueOf).collect(Collectors.joining(", "));
        out.println(format("""
                   Check that `%s` answers %s, eg with:
                   ```shell
                   curl -s -o /dev/null -w '%%{http_code}' %s
                   ```
                   If it doesn't: %s
                   """, url, expected, url, failure));
        out.flush();
    }

    @Override
    protected void checkCerts(StackId stackId, boolean uncachedAllowed) {
        out.println(format("Check that the certs of the domain names of the stack are available:%n%n```shell%nafon-cli.sh %s-issue-cert --check --stack %s%n```%n",
                           stackId.cloud().name().toLowerCase(java.util.Locale.ROOT), stackId));
        out.println(uncachedAllowed ? "A missing one is only warned about, as `CERTS_UNCACHED_ALLOWED` is true.\n" : "If one is missing: issue it, then rerun.\n");
        out.flush();
    }

    @Override
    protected void checkDatabasesConfigured(List<ComponentPlan.Database> databases) {
        out.println("Check that each database the stack uses is configured, ie these are set in the secret properties:\n");
        databases.forEach(database -> out.println(format("- `%s`, for the %s database", database.property(), database.component())));
        out.println(format("%nIf one is not set: set it, then rerun.%n"));
        out.flush();
    }

    @Override
    protected boolean exists(Path path) {
        return true;
    }

    @Override
    protected void checkNotBrokenSymlink(Path path) throws IOException {
        out.println(format("""
                   Check path `%s` is not a broken symlink.
                   """, path));
        out.flush();
    }

    @Override
    protected void deletePath(Path path) {
        out.println(format("Delete `%s`", path));
        out.flush();
    }

    @Override
    public String azureFirstFile(AfonPropertyProvider properties, String glob, boolean descendingOrder) {
        out.println("Get Azure first file:");
        String     bucket     = properties.getCatalogProperty("AZURE_BUCKET_NAME", "azure");
        String     account    = properties.getValue(AZURE_STORAGE_ACCOUNT);
        return format(
                "abfss://%s@%s.dfs.core.windows.net/%s",
                bucket,
                account,
                "latestName");
    }

    @Override
    public void runSnowflakeSql(AfonPropertyProvider properties, String[] statements) {
        out.println("Run Snowflake SQL:");
        for (String sql : statements) {
            out.println(format(
                    """
                    ```sql
                    %s
                    ```
                    """, sql));
            out.flush();
        }
    }
    
}
