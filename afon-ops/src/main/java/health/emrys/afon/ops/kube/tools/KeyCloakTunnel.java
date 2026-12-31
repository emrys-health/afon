package health.emrys.afon.ops.kube.tools;

import health.emrys.afon.cdk.StackDefinitions;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.ConfigUtils;
import health.emrys.afon.config.StackRole;
import health.emrys.afon.ops.kube.KubeClient;
import io.kubernetes.client.openapi.models.V1Container;
import io.kubernetes.client.openapi.models.V1EnvVar;
import io.kubernetes.client.openapi.models.V1Pod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static health.emrys.afon.config.AfonProperty.KEYCLOAK_CLOUD;
import static health.emrys.afon.config.AfonProperty.KEYCLOAK_KUBECONFIG;
import static health.emrys.afon.security.keycloak.KeyCloakConfigurer.KEYCLOAK_PORT;

/**
 * Reaches the admin side of KeyCloak, ie its admin REST API and the {@code master} realm, through a port-forward to its pod, as its
 * ingress may only admit {@code <CLOUD>_KEYCLOAK_ALLOWED_CIDRS} to it, which need not include this machine.
 *
 * <p>The pod is looked for in the cluster of {@code KEYCLOAK_KUBECONFIG} if the config names one, as a project's does for the Keycloak of
 * its identity project, and then of the cloud of {@code KEYCLOAK_CLOUD} if that is not the stacks', else in the cluster of the current kubectl context, which must be that of the cloud. If none runs there, as
 * when the stacks use the KeyCloak of another stack, eg a Polaris stack that of the identity stack, it is looked for in the cluster of the
 * identity stack of the cloud, by the kube config that its deploy writes, and reached there if it serves the OIDC domain of the stacks.
 * Else KeyCloak is reached through its public domain name, so this machine must then be admitted to it.
 *
 * <p>KeyCloak takes the requests through the tunnel as local ones, so it answers them over plain http, as the {@code master} realm
 * only requires https of external requests, and issues the tokens for its public domain name, {@code KC_HOSTNAME}, as it does for
 * those of its ingress.
 */
public final class KeyCloakTunnel {

    private static final Logger logger = LoggerFactory.getLogger(KeyCloakTunnel.class);

    /** The label of the KeyCloak pod, as {@code KeyCloakConfig} deploys it. */
    public static final String POD_LABEL = "app=keycloak";

    @FunctionalInterface
    public interface Call {
        /**
         * @param endpoint where KeyCloak is reached, ie {@code localhost:<port>} of the port-forward, or {@code null} for its public
         *                 domain name
         */
        void run(String endpoint) throws Exception;
    }

    private KeyCloakTunnel() {
    }

    /**
     * @return the cloud of the cluster that Keycloak is in: {@code KEYCLOAK_CLOUD} if the config names one, as a project's does when its identity is
     * on another cloud than its own, else the cloud of the stacks
     * @throws IllegalStateException if {@code KEYCLOAK_CLOUD} is not a cloud
     */
    static AfonCloud cloudOfKeycloak(AfonCloud cloud, AfonPropertyProvider properties) {
        String named = properties.getValue(KEYCLOAK_CLOUD, "");
        if (named == null || named.isBlank()) {
            return cloud;
        }
        try {
            return AfonCloud.valueOf(named.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("KEYCLOAK_CLOUD is '" + named + "', which is not a cloud: aws, azure or gcp");
        }
    }

    /**
     * The command that writes the kubeconfig at the path, which is {@code <afon home>/cdktf-<project stack>/kube/<stack>.config} for a project stack's, where
     * {@code <stack>} starts with its cloud, eg {@code afon-cli.sh manage-project-stack run idp aws-update-kube-config aws-keycloak} for {@code .../cdktf-idp/kube/aws-keycloak.config}.
     * Without the project stack, ie for another path, the command is that of the stack alone.
     */
    public static String writeCommand(Path kubeConfig) {
        String file = kubeConfig.getFileName().toString();
        String stack = file.endsWith(".config") ? file.substring(0, file.length() - ".config".length()) : file;
        int dash = stack.indexOf('-');
        String command = (dash > 0 ? stack.substring(0, dash) : "<cloud>") + "-update-kube-config " + stack;
        Path kube = kubeConfig.toAbsolutePath().getParent();
        Path cdktf = kube == null ? null : kube.getParent();
        String dir = cdktf == null || cdktf.getFileName() == null ? "" : cdktf.getFileName().toString();
        if (kube != null && kube.getFileName().toString().equals("kube") && dir.startsWith("cdktf-") && dir.length() > "cdktf-".length()) {
            return "afon-cli.sh manage-project-stack run " + dir.substring("cdktf-".length()) + " " + command;
        }
        return "afon-cli.sh " + command;
    }

    /**
     * Runs the call with the endpoint of a port-forward to the KeyCloak pod in the cluster of the cloud, closed when it returns, or
     * with {@code null} if no KeyCloak pod runs in that cluster.
     *
     * @throws IllegalStateException if the current kubectl context is not the cluster of the cloud
     */
    public static void run(AfonCloud cloud, AfonPropertyProvider properties, Call call) throws Exception {
        String configured = properties.getValue(KEYCLOAK_KUBECONFIG, "");
        Path kubeConfig = configured == null || configured.isBlank() ? null : Path.of(configured.trim());
        if (kubeConfig != null && !Files.isRegularFile(kubeConfig)) {
            throw new IllegalStateException("No kubeconfig " + kubeConfig + ", which KEYCLOAK_KUBECONFIG names for the cluster of Keycloak: write it with the command "
                                            + writeCommand(kubeConfig));
        }
        run(cloud, properties, kubeConfig, call);
    }

    /**
     * As {@link #run(AfonCloud, AfonPropertyProvider, Call)}, in the cluster of the kube config, if given, rather than the one that
     * {@code KUBECONFIG} or the stack says, eg the identity project's, which is not that of the project that runs this.
     *
     * @param kubeConfig the kube config of the cluster with KeyCloak in it, or {@code null} for the one that the ops commands act on
     */
    public static void run(AfonCloud cloud, AfonPropertyProvider properties, Path kubeConfig, Call call) throws Exception {
        try (KubeClient client = kubeConfig == null ? new KubeClient(properties) : new KubeClient(properties, kubeConfig.toString())) {
            // the kube config that is given is the identity project's, whose cluster is named after that project, so only its kind is checked
            if (kubeConfig == null) {
                client.requireContextOf(cloudOfKeycloak(cloud, properties));
            } else {
                client.requireContextKindOf(cloudOfKeycloak(cloud, properties));
            }
            Optional<String> pod = client.runningPodWithLabel(POD_LABEL);
            if (pod.isPresent()) {
                forward(client, pod.get(), call);
                return;
            }
            // a kube config that was given names the cluster that Keycloak is in, so no other is looked in
            if (kubeConfig == null && runInIdentityCluster(cloud, properties, call)) {
                return;
            }
            logger.warn("No running pod with the label {} in the kubectl context '{}', nor one of the identity stack that serves the domain "
                        + "of this one: calling Keycloak through its public domain name, which must admit this machine", POD_LABEL,
                        client.getContext());
            call.run(null);
        }
    }

    private static void forward(KubeClient client, String pod, Call call) throws Exception {
        try (PortForwarder forward = new PortForwarder(client, "default", pod, 0, KEYCLOAK_PORT)) {
            call.run("localhost:" + forward.localPort());
        }
    }

    /**
     * @return whether the call was run through a port-forward to the KeyCloak of the identity stack of the cloud of KeyCloak, which it
     * is only if that stack's cluster can be reached and its KeyCloak serves the OIDC domain of the stacks' cloud
     */
    private static boolean runInIdentityCluster(AfonCloud cloud, AfonPropertyProvider properties, Call call) throws Exception {
        Optional<Path> kubeConfig = StackDefinitions.withRole(cloudOfKeycloak(cloud, properties), StackRole.IDENTITY)
                                                    .map(stack -> Path.of(ConfigUtils.kubeConfigPath(stack.id())))
                                                    .filter(Files::isRegularFile);
        if (kubeConfig.isEmpty()) {
            return false;
        }
        String domain = properties.getOidcDomainName(cloud);
        KubeClient client;
        Optional<String> pod;
        try {
            client = new KubeClient(properties, kubeConfig.get().toString());
            pod = client.runningPodWithLabel(POD_LABEL);
            if (pod.isPresent() && client.pod("default", pod.get()).filter(found -> serves(found, domain)).isEmpty()) {
                pod = Optional.empty();
            }
        } catch (Exception e) {
            // eg the kube config of a stack since deleted
            logger.warn("Cannot look for Keycloak in the cluster of {}: {}", kubeConfig.get(), e.getMessage());
            return false;
        }
        try (client) {
            if (pod.isEmpty()) {
                return false;
            }
            forward(client, pod.get(), call);
            return true;
        }
    }

    /**
     * @return whether the KeyCloak of the pod serves the domain, as its {@code KC_HOSTNAME}, a URL or a host name, says
     */
    static boolean serves(V1Pod pod, String domain) {
        if (pod.getSpec() == null || domain == null || domain.isBlank()) {
            return false;
        }
        for (V1Container container : pod.getSpec().getContainers()) {
            for (V1EnvVar env : container.getEnv() == null ? java.util.List.<V1EnvVar>of() : container.getEnv()) {
                if ("KC_HOSTNAME".equals(env.getName()) && env.getValue() != null) {
                    String host = env.getValue().replaceFirst("^[a-zA-Z]+://", "").replaceFirst("[/:].*$", "");
                    return host.equalsIgnoreCase(domain.trim());
                }
            }
        }
        return false;
    }
}
