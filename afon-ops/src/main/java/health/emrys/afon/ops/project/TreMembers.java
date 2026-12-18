package health.emrys.afon.ops.project;

import health.emrys.afon.cdk.CdkHelper;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.GiteaAccess;
import health.emrys.afon.config.AfonUser;
import health.emrys.afon.config.AfonUserProvider;
import health.emrys.afon.ops.config.OpsPropertyProvider;
import health.emrys.afon.ops.kube.ExecResult;
import health.emrys.afon.ops.kube.KubeClient;
import health.emrys.afon.security.IdentityProvider;
import io.kubernetes.client.openapi.ApiException;

import java.io.IOException;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static health.emrys.afon.security.keycloak.KeyCloakConfigurer.KEYCLOAK_REALM;

/**
 * Makes a running TRE have the members that are declared, without redeploying it: the members' group in the identity, and, in the TRE's cluster,
 * the desktops, gate sessions and, in a project stack, Git tokens of those who are no longer members.
 */
public class TreMembers {

    /** The TRE's cluster. */
    @FunctionalInterface
    public interface Cluster {
        /**
         * Takes away what anyone who is not a member has in the TRE.
         *
         * @param projectStack the id of the project stack of the TRE, or {@code null} outside a project
         * @param members      the emails of all the members
         * @param removed      whether anyone has just been removed, whose sessions at the gate are then ended
         * @throws NotDeployed if there is no TRE to be reached
         */
        void reconcile(String projectStack, Collection<String> members, boolean removed) throws Exception;
    }

    /** There is no TRE to be reached, so nobody has anything in it that can be used. */
    public static class NotDeployed extends Exception {
        public NotDeployed(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final Cluster cluster;

    public TreMembers(Cluster cluster) {
        this.cluster = cluster;
    }

    /** @return those of the TRE whose config this runs in */
    public static TreMembers ofConfig() {
        return new TreMembers(TreMembers::inCluster);
    }

    /**
     * Outside a project: makes the members' group have the users who are declared members, and no others.  A user who is not in the identity is
     * made there, with the password declared.
     */
    public void syncEnv(IdentityProvider identity, AfonUserProvider users, PrintStream out, PrintStream err) throws IOException {
        List<AfonUser> declared = users.getMembers();
        if (declared.isEmpty()) {
            // far more likely a file that is not there than a TRE for nobody
            err.println("No member is declared, so the members are left as they are");
            return;
        }
        Map<String, String> current = identity.members();
        Map<String, String> wanted = new LinkedHashMap<>();
        for (AfonUser user : declared) {
            if (identity.findUser(user.email()).isEmpty()) {
                identity.createUser(identity.adminToken(), KEYCLOAK_REALM, user);
            }
            String userId = identity.findUser(user.email())
                                    .orElseThrow(() -> new IOException("Could not make the user " + user.email() + " in the identity"));
            wanted.put(userId, user.email());
            if (!current.containsKey(userId)) {
                identity.addMember(userId);
                out.printf("Added %s%n", user.email());
            }
        }
        List<String> removed = new ArrayList<>();
        current.forEach((userId, email) -> {
            if (!wanted.containsKey(userId)) {
                identity.removeMember(userId);
                removed.add(email);
                out.printf("Removed %s, and ended their sessions%n", email);
            }
        });
        reconcile(null, wanted.values(), !removed.isEmpty(), err);
    }

    /** As {@link Cluster#reconcile}, warning, rather than failing, if there is no TRE to be reached. */
    void reconcile(String projectStack, Collection<String> members, boolean removed, PrintStream err) throws IOException {
        try {
            cluster.reconcile(projectStack, members, removed);
        } catch (NotDeployed e) {
            err.println("The TRE was not reached, so nothing in it was changed (" + e.getMessage() + "): run sync-members again once it is up");
        } catch (Exception e) {
            throw new IOException("The members are changed, but a removed member's sessions, notebook server, desktop and Git tokens may remain in the TRE: "
                                  + "run sync-members again: " + e.getMessage(), e);
        }
    }

    private static void inCluster(String projectStack, Collection<String> members, boolean removed) throws Exception {
        OpsPropertyProvider properties = new OpsPropertyProvider();
        if (projectStack != null && !projectStack.equals(properties.getValue(AfonProperty.PROJECT_ID, ""))) {
            throw new IllegalStateException("this does not run in the home of project stack " + projectStack);
        }
        KubeClient kube;
        try {
            kube = new KubeClient(properties);
            kube.podForDeployment("default", "hub-deployment");
        } catch (ApiException e) {
            // 0 is no answer at all, and 404 a cluster without the hub
            if (e.getCode() == 0 || e.getCode() == 404) {
                throw new NotDeployed("no JupyterHub in the cluster", e);
            }
            throw e;
        } catch (RuntimeException e) {
            throw new NotDeployed(e.getMessage(), e);
        }
        try (kube) {
            if (removed) {
                restartGate(kube);
            }
            List<String> command = new ArrayList<>(List.of("python3", "/etc/jupyterhub/afon_desktop.py", "prune"));
            command.addAll(members);
            ExecResult result = kube.execInDeployment("default", "hub-deployment", "hub", command.toArray(String[]::new));
            if (!result.isSuccess()) {
                throw new IOException(result.toString());
            }
            String pruned = result.stdout().strip();
            if (!removed && !pruned.lines().reduce("0", (first, last) -> last).equals("0")) {
                restartGate(kube);
            }
            // where the members have Gitea tokens, which is not where its users are those of users.csv
            if (GiteaAccess.of(properties) != GiteaAccess.PASSWORD) {
                deleteGitTokens(kube, properties, members);
            }
        }
    }

    /** Gitea's tokens do not expire and need no sign-in, so those of anyone who is not a member are deleted. */
    private static void deleteGitTokens(KubeClient kube, OpsPropertyProvider properties, Collection<String> members) throws Exception {
        try {
            GiteaTokens.inCluster(kube, properties, tokens -> tokens.deleteAllButThoseOf(members)
                                                                    .forEach(email -> System.out.printf("Deleted the Git tokens of %s%n", email)));
        } catch (ApiException e) {
            if (e.getCode() != 404) {
                throw e;
            }
            // a TRE without Git
        }
    }

    /**
     * The gate keeps its sessions in memory, so restarting it ends them all: members are signed in again without being asked, as their session in
     * the identity stands, and a removed one, whose does not, is not.
     */
    private static void restartGate(KubeClient kube) throws ApiException {
        kube.deletePods("default", Map.of("app", CdkHelper.PROXY_SERVICE_NAME));
    }
}
