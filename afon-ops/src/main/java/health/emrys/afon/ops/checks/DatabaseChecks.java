package health.emrys.afon.ops.checks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import health.emrys.afon.cdk.DatabaseChecker;
import health.emrys.afon.cdk.StackDefinitions;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.StackId;
import health.emrys.afon.ops.steps.StepActions;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.lang.String.format;

/**
 * Explains the {@link DatabaseChecker}s that a failed apply of a stack names, from their Jobs and logs in its cluster: which database
 * the cluster cannot reach, the address it egresses from, and what to do about it.
 */
public class DatabaseChecks {

    /**
     * Runs a command, returning what it prints, or empty if it fails.
     */
    @FunctionalInterface
    public interface Commands {
        Optional<String> output(List<String> command);
    }

    private static final String JOB = "(" + DatabaseChecker.NAME_PREFIX + "[0-9a-f]{8})";

    // how the errors of tofu name a Job that failed, and not how its progress does, which is the same for one that passed
    private static final List<Pattern> FAILED = List.of(
        Pattern.compile("default/" + JOB + " is (?:in failed state|not in complete state)"),
        Pattern.compile("with kubernetes_job_v1\\." + JOB + ","));

    private static final String UNREACHABLE = "not reachable after";

    private final Commands commands;

    public DatabaseChecks(Commands commands) {
        this.commands = commands;
    }

    /** @return the names of the database checks that the output of tofu says failed */
    static List<String> failedChecks(String tofuOutput) {
        LinkedHashSet<String> failed = new LinkedHashSet<>();
        if (tofuOutput != null) {
            String plain = StepActions.plainOutput(tofuOutput);
            for (Pattern pattern : FAILED) {
                Matcher matcher = pattern.matcher(plain);
                while (matcher.find()) {
                    failed.add(matcher.group(1));
                }
            }
        }
        return List.copyOf(failed);
    }

    /**
     * @return what each database check that the output of tofu says failed means, and what to do, or empty if it names none
     */
    public String explain(String tofuOutput, StackId stackId, AfonPropertyProvider properties, String kubeConfig) {
        List<String> explanations = new ArrayList<>();
        for (String job : failedChecks(tofuOutput)) {
            explanations.add(explainCheck(job, stackId, properties, kubeConfig));
        }
        return String.join("\n", explanations);
    }

    private String explainCheck(String job, StackId stackId, AfonPropertyProvider properties, String kubeConfig) {
        List<String> kubectl = List.of("kubectl", "--kubeconfig", kubeConfig, "--namespace", "default");
        Optional<JsonNode> spec = commands.output(with(kubectl, "get", "job", job, "--output", "json")).flatMap(DatabaseChecks::json);
        String log = commands.output(with(kubectl, "logs", "job/" + job)).orElse("");
        Optional<String> unreachable = log.lines().filter(line -> line.startsWith(UNREACHABLE)).findFirst();
        if (spec.isEmpty() || unreachable.isEmpty()) {
            return format("""
                The database check %1$s of stack %2$s failed, but not saying that the database cannot be reached.  See why with:
                  kubectl --kubeconfig %3$s describe job %1$s
                  kubectl --kubeconfig %3$s logs job/%1$s
                """, job, stackId, kubeConfig);
        }
        String host = env(spec.get(), DatabaseChecker.HOST_ENV);
        String port = env(spec.get(), DatabaseChecker.PORT_ENV);
        String known = env(spec.get(), DatabaseChecker.EGRESS_IP_ENV);
        AfonCloud cloud = stackId.cloud();
        Optional<String> address = known.isBlank() ? lookUpEgressAddress(cloud, kubeConfig) : Optional.of(known);

        StringBuilder message = new StringBuilder();
        message.append(format("The cluster of stack %s cannot reach the database at %s:%s (%s).%n", stackId, host, port, unreachable.get()));
        message.append(address.map(ip -> format("The cluster egresses from %s.%n", ip))
                              .orElse("The address the cluster egresses from could not be looked up: see the outbound IP of the cluster.\n"));

        Optional<AfonProperty> pin = StackDefinitions.get(stackId).egressIpProperty(properties);
        boolean pinned = pin.map(property -> !properties.getValue(property, "").isBlank()).orElse(false);
        String cloudName = cloud.toString();
        // db-whitelist allows the pinned addresses, on the servers of the databases that the config names
        boolean whitelistable = databaseHosts(properties).contains(host);
        if (pinned && whitelistable) {
            message.append(format("Allow that address on the database's firewall, with: afon-cli.sh db-whitelist %s%n", cloudName));
        } else {
            message.append("Allow that address on the database's firewall.\n");
        }
        message.append("Then resume from the failed step, reported below: running from the start deletes the stack first.\n");
        if (!pinned && pin.isPresent()) {
            String allow = whitelistable ? format(", allow it with 'afon-cli.sh db-whitelist %s'", cloudName) : "";
            message.append(format("The address is not pinned, so a rebuild of the cluster changes it.  To keep one, run "
                                  + "'afon-cli.sh %s-egress-ip create %s', set %s to it%s, and deploy again.%n",
                                  cloudName, stackId, pin.get().getName(), allow));
        }
        return message.toString();
    }

    // those that db/whitelist.sh allows the addresses on
    private static List<String> databaseHosts(AfonPropertyProvider properties) {
        // jdbc:postgresql://host[:port]/database[?params]
        String keycloak = properties.getValue(AfonProperty.KEYCLOAK_DB_URL, "").trim()
                                    .replaceFirst("^jdbc:postgresql://", "")
                                    .replaceFirst("[:/].*", "");
        return List.of(properties.getValue(AfonProperty.POLARIS_DB_HOST, "").trim(),
                       keycloak,
                       properties.getValue(AfonProperty.GUACAMOLE_DB_HOST, "").trim(),
                       properties.getValue(AfonProperty.GITEA_DB_HOST, "").trim());
    }

    /**
     * @return the address the cluster of the kube config egresses from, for the clouds that only know it once deployed, if it
     * is not pinned
     */
    private Optional<String> lookUpEgressAddress(AfonCloud cloud, String kubeConfig) {
        Optional<String> context = commands.output(List.of("kubectl", "--kubeconfig", kubeConfig, "config", "current-context"))
                                           .map(String::strip);
        if (context.isEmpty()) {
            return Optional.empty();
        }
        return switch (cloud) {
            case AZURE -> azureAddress(context.get());
            case GCP -> gcpAddress(context.get());
            case AWS -> Optional.empty(); // the check is always given it
        };
    }

    private Optional<String> azureAddress(String cluster) {
        return value("az", "aks", "list", "--query", format("[?name=='%s'].resourceGroup | [0]", cluster), "--output", "tsv")
            .flatMap(group -> value("az", "aks", "show", "--name", cluster, "--resource-group", group, "--query",
                                    "networkProfile.loadBalancerProfile.effectiveOutboundIPs[0].id", "--output", "tsv"))
            .flatMap(id -> value("az", "network", "public-ip", "show", "--ids", id, "--query", "ipAddress", "--output", "tsv"));
    }

    // the context of a GKE cluster is gke_<project>_<region>_<cluster>, and its router is named after it, see GcpCloudProvider
    private Optional<String> gcpAddress(String context) {
        String[] parts = context.split("_", 4);
        if (parts.length != 4) {
            return Optional.empty();
        }
        return value("gcloud", "compute", "routers", "get-status", "gke-router-" + parts[3], "--project", parts[1], "--region", parts[2],
                     "--format", "value(result.natStatus[].autoAllocatedNatIps)")
            .map(addresses -> String.join(", ", Arrays.stream(addresses.split("[;,\\s\\[\\]']+")).filter(a -> !a.isBlank()).toList()));
    }

    private Optional<String> value(String... command) {
        return commands.output(List.of(command)).map(String::strip).filter(value -> !value.isEmpty() && !value.equals("None"));
    }

    private static List<String> with(List<String> command, String... args) {
        List<String> all = new ArrayList<>(command);
        all.addAll(List.of(args));
        return all;
    }

    private static Optional<JsonNode> json(String text) {
        try {
            return Optional.of(new ObjectMapper().readTree(text));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private static String env(JsonNode job, String name) {
        for (JsonNode variable : job.path("spec").path("template").path("spec").path("containers").path(0).path("env")) {
            if (name.equals(variable.path("name").asText())) {
                return variable.path("value").asText("");
            }
        }
        return "";
    }
}
