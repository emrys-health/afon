package health.emrys.afon.project;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * What is worth a warning before a project stack is run, though its file is valid.
 */
public final class ProjectStackChecks {

    private ProjectStackChecks() {
    }

    /**
     * @param env the config that the project stack is made from, read only if the project stack names no address
     * @return the address the project stack's cluster leaves from: the one it names, else the {@code <CLOUD>_EGRESS_IP} of the config it is made from,
     * which every project stack made from that env inherits, or {@code null} if there is none
     */
    public static @Nullable String egressIp(ProjectStack projectStack, Supplier<Properties> env) {
        if (projectStack.egressIp() != null) {
            return projectStack.egressIp();
        }
        String inherited = env.get().getProperty(projectStack.cloud().name() + "_EGRESS_IP", "").trim();
        return inherited.isEmpty() ? null : inherited;
    }

    /**
     * @param egressIp the address a project stack leaves from, see {@link #egressIp}
     * @return a warning for each other project stack of the cloud that leaves from the same address, as one reserved address serves one cluster: they
     * cannot be up at the same time
     */
    public static @NonNull List<String> sharedEgressIp(ProjectStack projectStack, List<ProjectStack> others, Function<ProjectStack, String> egressIp) {
        String ip = egressIp.apply(projectStack);
        if (ip == null) {
            return List.of();
        }
        return others.stream()
                     .filter(other -> !other.id().equals(projectStack.id()) && other.cloud() == projectStack.cloud())
                     .filter(other -> Objects.equals(ip, egressIp.apply(other)))
                     .map(other -> String.format("project stack %s and project stack %s both leave from %s, %s, and one address serves one cluster, so they cannot be "
                                                 + "up at the same time: reserve one with manage-project-stack egress-ip create <project-stack>, which makes it with %s-egress-ip, and name it in the egressIp of one of them",
                                                 projectStack.id(), other.id(), ip,
                                                 projectStack.egressIp() == null ? "that of the config they are made from" : "which " + projectStack.id() + " names",
                                                 projectStack.cloud().toString().toLowerCase(Locale.ROOT)))
                     .toList();
    }
}
