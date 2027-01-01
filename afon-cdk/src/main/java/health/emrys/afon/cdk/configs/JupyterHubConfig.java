package health.emrys.afon.cdk.configs;

import health.emrys.afon.spark.Constants;
import health.emrys.afon.cdk.CdkUtils;
import health.emrys.afon.cdk.CloudPlatform;
import health.emrys.afon.cdk.DockerImageResolver;
import health.emrys.afon.cdk.HealthCheck;
import health.emrys.afon.cdk.HttpsRoute;
import io.cdktn.cdktn.ITerraformDependable;
import io.cdktn.cdktn.TerraformStack;
import io.cdktn.providers.kubernetes.config_map.ConfigMap;
import io.cdktn.providers.kubernetes.config_map.ConfigMapMetadata;
import io.cdktn.providers.kubernetes.deployment.*;
import io.cdktn.providers.kubernetes.network_policy.*;
import io.cdktn.providers.kubernetes.role.Role;
import io.cdktn.providers.kubernetes.role.RoleMetadata;
import io.cdktn.providers.kubernetes.role.RoleRule;
import io.cdktn.providers.kubernetes.role_binding.RoleBinding;
import io.cdktn.providers.kubernetes.role_binding.RoleBindingMetadata;
import io.cdktn.providers.kubernetes.role_binding.RoleBindingRoleRef;
import io.cdktn.providers.kubernetes.role_binding.RoleBindingSubject;
import io.cdktn.providers.kubernetes.secret.Secret;
import io.cdktn.providers.kubernetes.secret.SecretMetadata;
import io.cdktn.providers.kubernetes.service.Service;
import io.cdktn.providers.kubernetes.service.ServiceSpecPort;
import io.cdktn.providers.kubernetes.service_account.ServiceAccount;
import io.cdktn.providers.kubernetes.service_account.ServiceAccountMetadata;
import health.emrys.afon.config.GitDomain;
import health.emrys.afon.config.GiteaAccess;
import health.emrys.afon.config.AfonCloudProperty;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.MemberClaim;
import org.slf4j.Logger;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.util.Objects;
import java.io.UncheckedIOException;
import java.io.InputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.*;

import static health.emrys.afon.cdk.CdkUtils.withAppKubernetesIoName;
import static health.emrys.afon.cdk.CdkHelper.clusterIpService;
import static health.emrys.afon.cdk.CdkHelper.JUPYTER_AUTH_INGRESS_NAME;
import static health.emrys.afon.cdk.CdkHelper.JUPYTER_GIT_INGRESS_NAME;
import static health.emrys.afon.cdk.CdkHelper.JUPYTER_INGRESS_NAME;
import static health.emrys.afon.cdk.CdkHelper.PROXY_PORT;
import static health.emrys.afon.cdk.CdkHelper.PROXY_SERVICE_NAME;
import static health.emrys.afon.cdk.CdkHelper.envFromSecret;
import static org.slf4j.LoggerFactory.getLogger;

/**
 * Deploys <a href="https://z2jh.jupyter.org/">JupyterHub</a>, which gives each authenticated user their own
 * single-user notebook <em>pod</em>, spawned on demand by {@code KubeSpawner} and torn down when idle, for
 * dynamic per-user isolation rather than one notebook server that every user shares.
 *
 * <p>Three long-lived components are deployed (mirroring the upstream Zero-to-JupyterHub layout,
 * but as plain Kubernetes resources rather than the Helm chart so it slots into the existing CDK
 * stacks):
 * <ul>
 *   <li>{@code hub} — the JupyterHub control plane. Authenticates users (behind the
 *       Pomerium gate in front, see below) and asks {@code KubeSpawner} to create one notebook
 *       pod per user. Listens on 8081.</li>
 *   <li>{@code proxy} — {@code configurable-http-proxy}. The public entrypoint (8000); routes
 *       {@code /hub} traffic to the hub and {@code /user/<name>} traffic to that user's notebook
 *       pod. Its routing table is reconfigured live by the hub over the API port (8001).</li>
 *   <li>per-user notebook pods — created at runtime by {@code KubeSpawner}, not declared here.</li>
 * </ul>
 *
 * <p>Authentication is fronted by Pomerium, so that the cloud's KeyCloak enforces MFA before any
 * request reaches the hub. The hub is also an OIDC client of that KeyCloak itself
 * ({@code GenericOAuthenticator}), so it can capture each user's token in {@code auth_state} and hand it
 * to their pod; as the user already has a KeyCloak session, this second login does not prompt them.
 * Pomerium points at the {@code proxy-public} ClusterIP service rather than at a single Jupyter pod.
 */
public class JupyterHubConfig {

    private static final Logger logger = getLogger(JupyterHubConfig.class);

    public static final int HUB_PORT         = 8081;
    private static final int PROXY_PUBLIC    = 8000;
    private static final int PROXY_API       = 8001;
    /**
     * Port the hub-facing {@code jupyterhub-singleuser} server binds to. It is NOT 8888: that is
     * reserved for the plain, token-less Jupyter the image runs on 127.0.0.1:8888 for the user to
     * work in via the VNC desktop ({@code http://localhost:8888}). The hub server exists only so
     * the hub considers the pod healthy; users never reach it (its public path is blocked).
     */
    public static final int SINGLEUSER_PORT  = 8090;
    /**
     * Port the in-pod VNC server listens on (display :1) — Guacamole connects here per user.
     */
    public static final int VNC_PORT         = 5901;
    /**
     * VNC authentication only uses the first 8 characters of a password; both x11vnc and Guacamole silently drop the rest.
     */
    static final String VNC_SECRET_PREFIX = "vnc-password-";
    /**
     * Key, in each user's {@value #VNC_SECRET_PREFIX}{@code <slug>} Secret, of their VNC password.
     */
    private static final String VNC_PASSWORD_KEY = "password";

    private static final String HUB_SVC          = "hub";
    private static final String PROXY_PUBLIC_SVC = "proxy-public";
    private static final String PROXY_API_SVC    = "proxy-api";
    private static final String CONFIG_MAP_NAME  = "hub-config";
    private static final String CONFIG_FILE      = "jupyterhub_config.py";
    private static final String CONFIG_MOUNT     = "/etc/jupyterhub";
    /** The secret that holds the hub's secrets. */
    public static final String SECRET_NAME      = "jupyterhub-secrets";
    /** The key, in {@link #SECRET_NAME}, of the token of the hub's service for the smoke tests, see {@link #SMOKE_SERVICE}. */
    public static final String SMOKE_API_TOKEN_KEY = "smoke.apiToken";
    /**
     * The hub's service for the smoke tests, which only a TRE that lists smoke members has: it has a token of its own for the hub's API, and a role of only what they need, which is to read users and start and stop their
     * servers, so that nothing has to mint the token of a user, which the hub then keeps for ever.  Not {@code admin:users}, which includes {@code admin:auth_state}, the
     * OIDC tokens that the hub keeps of its users.
     */
    public static final String SMOKE_SERVICE = "afon-smoke";

    /**
     * JupyterHub owns the domain root so that a bare visit to the domain lands on the hub, which
     * auto-spawns the user's pod and then hands off to Guacamole (served under {@link #GUACAMOLE_PATH})
     * to stream that pod's desktop.
     */
    static final String HUB_BASE_URL    = "/";
    /**
     * Sub-path Guacamole is served under (its default servlet context) now that the hub owns root.
     * The post-spawn redirect and the Pomerium upstream both point here.
     */
    static final String GUACAMOLE_PATH  = "/guacamole/";
    /**
     * KubeSpawner stamps this label (value = the user's slug) on each pod; the per-user VNC Service selects it.
     */
    private static final String GUACAMOLE_USER = "guacamole-user";

    /**
     * Label KubeSpawner stamps on every notebook pod it spawns (see {@code extra_labels} in
     * {@link #jupyterhubConfigPy()}). It is the handle the egress {@code NetworkPolicy} selects on:
     * the pods that need locking down are the per-user notebooks — where user code actually runs —
     * not the hub/proxy control plane. Those pods do not exist at synth time, so a label the spawner
     * applies is the only way to write a policy for them up front.
     */
    private static final String SINGLEUSER_LABEL_KEY   = "afon-role";
    private static final String SINGLEUSER_LABEL_VALUE = "jupyter-singleuser";

    /** The variable of a notebook pod naming the file of the Trino coordinator's certificate, which it is to trust. */
    public static final String TRINO_CA_CERT_ENV = "TRINO_CA_CERT";

    /** Where a notebook pod has the Trino coordinator's certificate, as {@link TrinoWorkloads#TLS_CA_KEY}. */
    static final String TRINO_CA_DIR = "/etc/trino-tls";


    /**
     * Upstreams the Pomerium MFA gate fronts, on a single domain, both behind the same OIDC/MFA
     * gate and PPL policy. Pomerium routes {@code /guacamole/*} to Guacamole and everything else to
     * the JupyterHub public proxy (the hub at {@code /hub/*} and the spawned single-user notebooks
     * at {@code /user/*}, with {@code /hub/admin} refused). The hub owns the root so a bare visit
     * to the domain lands on it and auto-spawns the user's pod before handing off to Guacamole.
     */
    public static final List<String> MFA_UPSTREAMS = List.of(
        "http://" + GuacamoleConfig.SVC_NAME + ":" + GuacamoleConfig.WEB_PORT + GUACAMOLE_PATH,
        "http://" + PROXY_PUBLIC_SVC + ":" + PROXY_PUBLIC + HUB_BASE_URL);

    /**
     * Package-visible: {@link NetworkConfig} selects on these to allow the spawned notebook pods
     * to reach the hub. A single-user server that cannot reach the hub fails to register and the
     * spawn times out, so this peer is mandatory, not optional.
     */
    public static final Map<String, String> HUB_LABELS   = Map.of("app", "jupyterhub-hub");
    private static final   Map<String, String> PROXY_LABELS      = Map.of("app", "jupyterhub-proxy");
    /**
     * Selector for the pods KubeSpawner spawns, matching the labels it stamps on them.
     */
    public static final Map<String, String> USER_POD_LABELS =
        Map.of(SINGLEUSER_LABEL_KEY, SINGLEUSER_LABEL_VALUE);

    /**
     * Label of the user's OIDC {@code sub}, stamped when any {@link #auditPodLabels audit label} is.
     */
    static final String AUDIT_USER_LABEL = "audit/user-id";

    private static final String   TLS_SECRET_NAME      = "jupyter-secret";
    private static final String   AUTH_TLS_SECRET_NAME = "jupyter-auth-secret";
    private static final String   GIT_TLS_SECRET_NAME  = "jupyter-git-secret";
    private static final String   JUPYTER_ALB_GROUP    = "jupyter";
    private static final Duration JUPYTER_IDLE_TIMEOUT = Duration.ofHours(1);

    private final   TerraformStack                stack;
    private final   CloudPlatform                 platform;
    private final   List<ITerraformDependable>    issuerDependencies;
    private final   String                        jupyterPassword;
    protected final AfonPropertyProvider          properties;
    private final   DockerImageResolver           images;
    /** Whether the stack has Gitea, which the hub gives the members' tokens to, and the gate may serve. */
    private final   boolean                       git;

    /** A hub of a stack without Gitea. */
    public JupyterHubConfig(
        TerraformStack stack,
        CloudPlatform platform,
        AfonPropertyProvider properties,
        List<ITerraformDependable> issuerDependencies,
        DockerImageResolver images) {
        this(stack, platform, properties, issuerDependencies, images, false);
    }

    /**
     * @param platform           the cloud to deploy to, whose own properties configure the hub, eg
     *                           {@code AWS_JUPYTER_DOMAIN_NAME}
     * @param issuerDependencies what must exist before the hub starts, because it does OIDC discovery against the
     *                           issuer hostname on startup (see {@code _discover} in the hub config), eg the issuer's
     *                           DNS record
     * @param git                whether the stack has Gitea, see {@link GiteaAccess}: the gate serves it, or the hub makes the members' tokens for it
     */
    public JupyterHubConfig(
        TerraformStack stack,
        CloudPlatform platform,
        AfonPropertyProvider properties,
        List<ITerraformDependable> issuerDependencies,
        DockerImageResolver images,
        boolean git) {
        this.git             = git;
        this.images          = images;
        this.stack           = stack;
        this.platform        = platform;
        this.issuerDependencies = List.copyOf(issuerDependencies);
        this.properties      = properties;
        this.jupyterPassword = properties.getValue(AfonProperty.JUPYTER_VNC_PASSWORD);
        if (jupyterPassword == null || jupyterPassword.isBlank()) {
            throw new IllegalArgumentException("JUPYTER_VNC_PASSWORD must be set, as the users' VNC passwords are derived from it");
        }
    }

    /**
     * @return the pod selector the egress {@code NetworkPolicy} should be written against — the
     *         labels on the per-user notebook pods KubeSpawner spawns, not on the hub or proxy.
     */
    public Map<String, String> deployJupyterHub(List<ITerraformDependable> eksDependOn) {
        // KubeSpawner (running inside the hub pod) needs to create/watch/delete the per-user
        // notebook pods, the events they emit and the secrets/PVCs it mounts into them. Scope the
        // permission to the namespace with a Role + ServiceAccount rather than a ClusterRole.
        ServiceAccount hubServiceAccount = ServiceAccount.Builder
            .create(stack, "jupyterhubServiceAccount")
            .metadata(ServiceAccountMetadata.builder()
                                            .name(HUB_SVC)
                                            .namespace("default")
                                            .build())
            .dependsOn(eksDependOn)
            .build();

        Role hubRole = Role.Builder
            .create(stack, "jupyterhubRole")
            .metadata(RoleMetadata.builder()
                                  .name(HUB_SVC)
                                  .namespace("default")
                                  .build())
            .rule(List.of(
                RoleRule.builder()
                        .apiGroups(List.of(""))
                        .resources(List.of("pods", "persistentvolumeclaims", "secrets", "services"))
                        .verbs(List.of("get", "watch", "list", "create", "delete"))
                        .build(),
                RoleRule.builder()
                        .apiGroups(List.of(""))
                        .resources(List.of("events"))
                        .verbs(List.of("get", "watch", "list"))
                        .build()))
            .dependsOn(eksDependOn)
            .build();

        RoleBinding hubRoleBinding = RoleBinding.Builder
            .create(stack, "jupyterhubRoleBinding")
            .metadata(RoleBindingMetadata.builder()
                                         .name(HUB_SVC)
                                         .namespace("default")
                                         .build())
            .roleRef(RoleBindingRoleRef.builder()
                                       .apiGroup("rbac.authorization.k8s.io")
                                       .kind("Role")
                                       .name(hubRole.getMetadata().getName())
                                       .build())
            .subject(List.of(RoleBindingSubject.builder()
                                               .kind("ServiceAccount")
                                               .name(hubServiceAccount.getMetadata().getName())
                                               .namespace("default")
                                               .build()))
            .dependsOn(List.of(hubRole, hubServiceAccount))
            .build();

        // Secrets the hub needs:
        //  - proxy.token / hub.cookieSecret: shared with the proxy and used to sign cookies;
        //    derived deterministically from an existing secret so restarts don't log everyone out.
        //  - hub.cryptKey: encrypts auth_state (the captured OIDC tokens) at rest in the hub DB.
        //  - oauth.clientId / oauth.clientSecret: the OIDC client credentials (same provider as
        //    Pomerium) JupyterHub uses to log users in and obtain their tokens.
        String cookieSecret = properties.getValue(AfonProperty.OAUTH2_COOKIE_SECRET);
        Secret hubSecret = Secret.Builder
            .create(stack, "jupyterhubSecret")
            .metadata(SecretMetadata.builder()
                                    .name(SECRET_NAME)
                                    .namespace("default")
                                    .build())
            .data(hubSecrets(cookieSecret))
            .dependsOn(eksDependOn)
            .build();

        ConfigMap hubConfig = ConfigMap.Builder
            .create(stack, "jupyterhubConfigMap")
            .metadata(ConfigMapMetadata.builder()
                                       .name(CONFIG_MAP_NAME)
                                       .namespace("default")
                                       .build())
            .data(Map.of(CONFIG_FILE, jupyterhubConfigPy(), DESKTOP_MODULE_FILE, desktopModule(),
                          GIT_MODULE_FILE, resource(GIT_MODULE_FILE)))
            .dependsOn(eksDependOn)
            .build();

        List<ITerraformDependable> hubDeps = new ArrayList<>(eksDependOn);
        hubDeps.add(hubRoleBinding);
        hubDeps.add(hubSecret);
        hubDeps.add(hubConfig);
        hubDeps.addAll(issuerDependencies());
        deployHub(hubDeps);

        List<ITerraformDependable> proxyDeps = new ArrayList<>(eksDependOn);
        proxyDeps.add(hubSecret);
        deployProxy(proxyDeps);

        // Public entrypoint for the JupyterHub side of the MFA gate (login + spawn).
        List<ServiceSpecPort> ports = List.of(ServiceSpecPort.builder()
                                                             .name("http")
                                                             .port(PROXY_PUBLIC)
                                                             .targetPort(String.valueOf(PROXY_PUBLIC))
                                                             .protocol("TCP")
                                                             .build());
        Service proxyPublic = clusterIpService(eksDependOn, PROXY_LABELS, PROXY_PUBLIC_SVC, ports, stack);

        // Guacamole streams each user's pod desktop. Transparent SSO: no Guacamole login page — the
        // guacamole-auth-header extension trusts the X-Pomerium-Claim-Email header Pomerium sets, and
        // guacamole-auth-jdbc (backed by the shared RDS Postgres) serves each user their own
        // connection. A one-shot Job creates the DB/schema; the hub makes each user's VNC Service,
        // password and connection when they first spawn, see afon_desktop.py.
        GuacamoleConfig.DbConfig guacamoleDb = GuacamoleConfig.DbConfig.create(properties);
        List<ITerraformDependable> guacamoleDependsOn = new ArrayList<>(eksDependOn);
        guacamoleDependsOn.add(platform.databaseReachable(guacamoleDb.host(), guacamoleDb.port(), images));
        new GuacamoleConfig(
            stack,
            guacamoleDependsOn,
            images,
            guacamoleDb,
            PomeriumConfig.IDENTITY_HEADER,
            properties.getValue(AfonProperty.AFON_THEME, "emrys-afon"));

        // A single Pomerium MFA gate fronts both JupyterHub (root) and Guacamole (/guacamole/),
        // so users authenticate once, spawn their pod via the hub, then reach its desktop through
        // Guacamole — all behind the same OIDC/MFA login and per-request member policy.
        List<ITerraformDependable> mfaDeps = new ArrayList<>(eksDependOn);
        mfaDeps.add(proxyPublic);
        getMFAConfig(mfaDeps);

        configureHttpsAndDNS();
        onlyHubAndGuacamoleIngress();

        return USER_POD_LABELS;
    }

    /** The name of the {@link NetworkPolicy} that only lets the hub and Guacamole reach the notebook pods. */
    static final String INGRESS_POLICY_NAME = "jupyter-only-from-hub-and-guacamole";

    /**
     * Lets only the hub, on {@link #SINGLEUSER_PORT}, which it calls to check that a spawned server is up, and Guacamole, on
     * {@link #VNC_PORT}, which it streams the desktop from, reach the notebook pods.  Every other pod, eg another user's
     * notebook, Spark or Trino, cannot connect to them at all.
     *
     * <p>The JupyterHub proxy is left out, although it serves {@code /user/<name>/} from {@link #SINGLEUSER_PORT}: the
     * desktop, through Guacamole, is then the only way into a pod, as the browser cannot reach it through the proxy.  Users
     * never work in that server, which only exists for the hub to see the pod as healthy, so all that is lost is the page the
     * hub sent the browser to after a spawn without {@code ?next}, which it no longer does, see {@code redirect_to_server}.
     */
    private void onlyHubAndGuacamoleIngress() {
        NetworkPolicy.Builder.create(stack, "jupyterIngressPolicy")
                             .metadata(NetworkPolicyMetadata.builder()
                                                            .name(INGRESS_POLICY_NAME)
                                                            .namespace("default")
                                                            .build())
                             .spec(NetworkPolicySpec.builder()
                                                    .podSelector(NetworkPolicySpecPodSelector.builder()
                                                                                             .matchLabels(USER_POD_LABELS)
                                                                                             .build())
                                                    .policyTypes(List.of("Ingress"))
                                                    .ingress(List.of(
                                                        ingressFrom(HUB_LABELS, SINGLEUSER_PORT),
                                                        ingressFrom(GuacamoleConfig.LABELS, VNC_PORT)))
                                                    .build())
                             .build();
    }

    /** From the pods of the namespace with the labels, on the port, over TCP. */
    private static NetworkPolicySpecIngress ingressFrom(Map<String, String> labels, int port) {
        return NetworkPolicySpecIngress
            .builder()
            .from(List.of(NetworkPolicySpecIngressFrom
                              .builder()
                              .podSelector(NetworkPolicySpecIngressFromPodSelector.builder().matchLabels(labels).build())
                              .build()))
            .ports(List.of(NetworkPolicySpecIngressPorts.builder()
                                                        .protocol("TCP")
                                                        .port(String.valueOf(port))
                                                        .build()))
            .build();
    }

    /** Where Gitea is called in the cluster, by the hub and the notebooks. */
    static final String GITEA_URL = "http://gitea-http:" + GiteaConfig.HTTP_PORT;

    /** The module of the hub that makes a user's desktop, mounted next to its config. */
    static final String DESKTOP_MODULE_FILE = "afon_desktop.py";

    /** The module of the hub that makes a user's account and token in Gitea, see {@link GiteaAccess#TOKEN}. */
    static final String GIT_MODULE_FILE = "afon_git.py";

    private static String desktopModule() {
        return resource(DESKTOP_MODULE_FILE);
    }

    private static String resource(String file) {
        try (InputStream in = JupyterHubConfig.class.getResourceAsStream("/jupyterhub/" + file)) {
            return new String(Objects.requireNonNull(in, file).readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Whether the hub makes the members' accounts and tokens in Gitea. */
    private boolean makesGitTokens() {
        return git && GiteaAccess.of(properties) == GiteaAccess.TOKEN;
    }

    private static DeploymentSpecTemplateSpecContainerEnv env(String name, String value) {
        return DeploymentSpecTemplateSpecContainerEnv.builder().name(name).value(value).build();
    }

    private List<DeploymentSpecTemplateSpecContainerEnv> hubEnvironment() {
        List<DeploymentSpecTemplateSpecContainerEnv> env = new ArrayList<>(List.of(
            envFromSecret("CONFIGPROXY_AUTH_TOKEN", SECRET_NAME, "proxy.token"),
            envFromSecret("JPY_COOKIE_SECRET", SECRET_NAME, "hub.cookieSecret"),
            envFromSecret("JUPYTERHUB_CRYPT_KEY", SECRET_NAME, "hub.cryptKey")));
        if (hasSmokeService()) {
            env.add(envFromSecret("AFON_SMOKE_API_TOKEN", SECRET_NAME, SMOKE_API_TOKEN_KEY));
        }
        env.add(envFromSecret("OAUTH_CLIENT_ID", SECRET_NAME, "oauth.clientId"));
        env.add(envFromSecret("OAUTH_CLIENT_SECRET", SECRET_NAME, "oauth.clientSecret"));
        // what afon_desktop.py makes a user's desktop with
        env.add(envFromSecret("AFON_VNC_KEY", SECRET_NAME, "vnc.key"));
        if (makesGitTokens()) {
            // what afon_git.py makes the members' accounts and tokens with
            env.add(env("AFON_GITEA_URL", GITEA_URL));
            env.add(envFromSecret("AFON_GITEA_ADMIN_USER", SECRET_NAME, "gitea.adminUser"));
            env.add(envFromSecret("AFON_GITEA_ADMIN_PASSWORD", SECRET_NAME, "gitea.adminPassword"));
        }
        GuacamoleConfig.DbConfig db = GuacamoleConfig.DbConfig.create(properties);
        env.add(env("AFON_GUAC_DB_HOST", db.host()));
        env.add(env("AFON_GUAC_DB_PORT", String.valueOf(db.port())));
        env.add(env("AFON_GUAC_DB_NAME", db.database()));
        env.add(env("AFON_GUAC_DB_USER", db.user()));
        env.add(envFromSecret("AFON_GUAC_DB_PASSWORD", SECRET_NAME, "guacamole.dbPassword"));
        return env;
    }

    private Map<String, String> hubSecrets(String cookieSecret) {
        Map<String, String> data = new java.util.LinkedHashMap<>();
        data.put("proxy.token", sha256Hex("proxy-token:" + cookieSecret));
        data.put("hub.cookieSecret", sha256Hex("cookie-secret:" + cookieSecret));
        data.put("hub.cryptKey", sha256Hex("crypt-key:" + cookieSecret));
        if (hasSmokeService()) {
            data.put(SMOKE_API_TOKEN_KEY, sha256Hex("smoke-api-token:" + cookieSecret));
        }
        data.put("oauth.clientId", oauthClientId());
        data.put("oauth.clientSecret", oauthClientSecret());
        data.put("vnc.key", jupyterPassword);
        data.put("guacamole.dbPassword", GuacamoleConfig.DbConfig.create(properties).password());
        if (makesGitTokens()) {
            data.put("gitea.adminUser", properties.getValue(AfonProperty.GITEA_ADMIN_USERNAME));
            data.put("gitea.adminPassword", properties.getValue(AfonProperty.GITEA_ADMIN_PASSWORD));
        }
        return data;
    }

    private void deployHub(List<ITerraformDependable> dependsOn) {
        DeploymentSpecTemplateSpecContainer hubContainer = DeploymentSpecTemplateSpecContainer
            .builder()
            .name("hub")
            .image(images.jupyterhubHub())
            .command(List.of("jupyterhub"))
            .args(List.of("--config", CONFIG_MOUNT + "/" + CONFIG_FILE))
            .env(hubEnvironment())
            .port(List.of(DeploymentSpecTemplateSpecContainerPort.builder()
                                                                 .containerPort(HUB_PORT)
                                                                 .protocol("TCP")
                                                                 .build()))
            .volumeMount(List.of(DeploymentSpecTemplateSpecContainerVolumeMount
                                     .builder()
                                     .name("config")
                                     .mountPath(CONFIG_MOUNT)
                                     .readOnly(true)
                                     .build()))
            .build();

        DeploymentSpecTemplateSpecVolume configVolume = DeploymentSpecTemplateSpecVolume
            .builder()
            .name("config")
            .configMap(DeploymentSpecTemplateSpecVolumeConfigMap.builder()
                                                                .name(CONFIG_MAP_NAME)
                                                                .build())
            .build();

        // Built directly (rather than via CdkUtils.deploy) so the pod runs under the `hub`
        // ServiceAccount that grants KubeSpawner its pod-management permissions.
        Deployment.Builder
            .create(stack, "jupyterhubHubDeployment")
            .dependsOn(dependsOn)
            // Longer than the in-config OIDC discovery poll (see jupyterhubConfigPy), so Terraform is
            // still waiting when the hub finally reaches the issuer instead of giving up underneath it.
            .timeouts(DeploymentTimeouts.builder().create("15m").build())
            .metadata(DeploymentMetadata.builder()
                                        .name("hub-deployment")
                                        .labels(HUB_LABELS)
                                        .build())
            .spec(DeploymentSpec.builder()
                                .replicas("1")
                                .selector(DeploymentSpecSelector.builder()
                                                                .matchLabels(HUB_LABELS)
                                                                .build())
                                .template(DeploymentSpecTemplate
                                              .builder()
                                              .metadata(DeploymentSpecTemplateMetadata
                                                            .builder()
                                                            .labels(withAppKubernetesIoName(HUB_LABELS))
                                                            .build())
                                              .spec(DeploymentSpecTemplateSpec
                                                        .builder()
                                                        .serviceAccountName(HUB_SVC)
                                                        .container(List.of(hubContainer))
                                                        .volume(List.of(configVolume))
                                                        .build())
                                              .build())
                                .build())
            .build();

        List<ServiceSpecPort> ports = List.of(ServiceSpecPort.builder()
                                                             .name("hub")
                                                             .port(HUB_PORT)
                                                             .targetPort(String.valueOf(HUB_PORT))
                                                             .protocol("TCP")
                                                             .build());
        clusterIpService(dependsOn, HUB_LABELS, HUB_SVC, ports, stack);
    }

    private void deployProxy(List<ITerraformDependable> dependsOn) {
        // configurable-http-proxy: 8000 is the public listener, 8001 is the API the hub drives to
        // (re)configure routes. The shared token must match the hub's CONFIGPROXY_AUTH_TOKEN.
        DeploymentSpecTemplateSpecContainer proxyContainer = DeploymentSpecTemplateSpecContainer
            .builder()
            .name("chp")
            .image(images.jupyterhubProxy())
            .command(List.of("configurable-http-proxy"))
            .args(List.of(
                "--ip=0.0.0.0",
                "--port=" + PROXY_PUBLIC,
                "--api-ip=0.0.0.0",
                "--api-port=" + PROXY_API,
                "--default-target=http://" + HUB_SVC + ":" + HUB_PORT,
                "--error-target=http://" + HUB_SVC + ":" + HUB_PORT + "/hub/error"))
            .env(List.of(envFromSecret("CONFIGPROXY_AUTH_TOKEN", SECRET_NAME, "proxy.token")))
            .port(List.of(
                DeploymentSpecTemplateSpecContainerPort.builder()
                                                       .containerPort(PROXY_PUBLIC)
                                                       .protocol("TCP")
                                                       .build(),
                DeploymentSpecTemplateSpecContainerPort.builder()
                                                       .containerPort(PROXY_API)
                                                       .protocol("TCP")
                                                       .build()))
            .build();

        CdkUtils.deploy(stack, dependsOn, PROXY_LABELS, List.of(proxyContainer), List.of(), "jupyterhub-proxy");

        List<ServiceSpecPort> ports = List.of(ServiceSpecPort.builder()
                                                             .name("api")
                                                             .port(PROXY_API)
                                                             .targetPort(String.valueOf(PROXY_API))
                                                             .protocol("TCP")
                                                             .build());
        clusterIpService(dependsOn, PROXY_LABELS, PROXY_API_SVC, ports, stack);
    }

    /**
     * The hub's runtime configuration. Points KubeSpawner at the same notebook image the single-pod
     * deployment uses, tells the hub how to reach the externally-run proxy, and — since Pomerium
     * is the real authentication gate — lets any username straight through.
     */
    private String jupyterhubConfigPy() {
        String issuer = properties.getOidcIssuerUrl(platform.cloud());
        logger.info("login at: https://{}/", jupyterDomain());
        return """
               import base64, os, json, re, sys, time
               from urllib.request import urlopen
               from tornado import web
               sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
               import afon_desktop
               import afon_git

               def _discover(url, deadline_s=600, interval_s=5):
                   # The issuer is a public, ALB-backed hostname whose DNS record only appears once the
                   # load balancer is provisioned — minutes after this pod is first scheduled. Poll in
                   # process rather than letting the exception kill us: a crash here means the container
                   # restarts under CrashLoopBackOff, and once that backoff reaches its 5-minute cap the
                   # hub sits idle long past the point where the issuer became reachable.
                   deadline = time.monotonic() + deadline_s
                   while True:
                       try:
                           return json.load(urlopen(url))
                       except Exception as e:
                           if time.monotonic() >= deadline:
                               raise
                           print('waiting for OIDC issuer ' + url + ': ' + str(e), flush=True)
                           time.sleep(interval_s)

               c = get_config()  # noqa
               
               # --- The hub owns the domain root. ---
               c.JupyterHub.base_url = '%7$s'
               # A bare visit to the domain root auto-spawns the user's pod and then hands off to
               # Guacamole, which streams that pod's VNC desktop. Sending root traffic to the spawn
               # page makes it auto-submit (there is no options form); ?next redirects the browser to
               # Guacamole once the pod is up, rather than to the single-user web UI, which the
               # browser cannot reach (see redirect_to_server below). Keep ?next: without it a spawn
               # ends on /hub/home, not the desktop.
               c.JupyterHub.default_url = '/hub/spawn?next=%13$s'
               
               # --- Proxy runs in its own pod (configurable-http-proxy), not inside the hub. ---
               c.ConfigurableHTTPProxy.should_start = False
               c.ConfigurableHTTPProxy.api_url = 'http://%1$s:%2$d'
               
               # --- How spawned notebook pods reach the hub. ---
               c.JupyterHub.hub_ip = '0.0.0.0'
               c.JupyterHub.hub_connect_ip = '%3$s'
               c.JupyterHub.hub_port = %4$d
               c.JupyterHub.cleanup_servers = False
               # Never send the browser to the single-user server at /user/<name>/. Only the hub and
               # Guacamole may reach a notebook pod (see onlyHubAndGuacamoleIngress), not the proxy that
               # serves /user/*, so that the desktop is the only way into the pod: that page would not load.
               # With ?next (above) the browser goes to Guacamole; without it, eg from a bookmark of
               # /hub/spawn or the Start My Server button, it now goes to /hub/home instead.
               c.JupyterHub.redirect_to_server = False
               
               # --- One pod per user, spawned on demand by KubeSpawner. ---
               c.JupyterHub.spawner_class = 'kubespawner.KubeSpawner'
               c.KubeSpawner.namespace = os.environ.get('POD_NAMESPACE', 'default')
               c.KubeSpawner.image = '%5$s'
               # Re-pull on every spawn so a rebuilt image under the same tag is picked up.
               c.KubeSpawner.image_pull_policy = 'Always'
               c.KubeSpawner.port = %6$d
               c.KubeSpawner.start_timeout = 300
               c.KubeSpawner.http_timeout = 120
               # The create-pod call is answered only once the admission webhooks have answered: Kyverno checks the image's signature
               # and digest with its registry, which takes seconds, and longer when the registry limits the pulls (Docker Hub's
               # TOOMANYREQUESTS).  KubeSpawner gives each call 3 seconds, and the retries 30 in all, by default, so the spawn failed
               # with "Could not create pod" although the pod would have been admitted.
               c.KubeSpawner.k8s_api_request_timeout = 30
               c.KubeSpawner.k8s_api_request_retry_timeout = 120
               # One in-pod VNC session per single-user server (see start-vnc.sh in the image). Its
               # password, JUPYTER_VNC_PASSWORD, is the user's own, so is set by the auth_state hook below.
               c.KubeSpawner.environment = {'JUPYTER_VNC_SESSIONS': '1', '%20$s': '%22$s/%21$s'}
               # The certificate of the Trino coordinator, which is self-signed (see TrinoWorkloads#createCertificateCommand),
               # so that a notebook can trust https://trino:8443, eg with trino.dbapi.connect(..., verify=os.environ['%20$s']).
               # Only its certificate: the Secret holds the coordinator's private key too, which no notebook may read.  Optional,
               # as a stack without Trino has no such Secret, and a pod that mounted it otherwise would never start.
               c.KubeSpawner.volumes = [{'name': 'trino-tls', 'secret': {
                   'secretName': '%23$s', 'optional': True, 'items': [{'key': '%21$s', 'path': '%21$s'}]}}]
               c.KubeSpawner.volume_mounts = [{'name': 'trino-tls', 'mountPath': '%22$s', 'readOnly': True}]
               # Stamp every spawned pod so the egress NetworkPolicy (NetworkConfig) selects it. The
               # per-user guacamole-user label is added on top of this by the auth_state hook below.
               c.KubeSpawner.extra_labels = {'%14$s': '%15$s'}
               # The workspace identity, for an auditor, if configured.
               _AUDIT_LABELS = {%16$s}
               c.KubeSpawner.extra_labels.update(_AUDIT_LABELS)
               # A valid Kubernetes label value.
               _LABEL_VALUE = re.compile('[A-Za-z0-9]([A-Za-z0-9._-]{0,61}[A-Za-z0-9])?')
               
               # --- OIDC login against the same provider Pomerium uses. JupyterHub is the OAuth
               #     client itself (not DummyAuthenticator) so it can capture each user's token via
               #     auth_state and hand it to their pod. Endpoints come from the issuer's discovery
               #     document, keeping this provider-agnostic. ---
               _issuer = '%9$s'.rstrip('/')
               _oidc = _discover(_issuer + '/.well-known/openid-configuration')
               c.JupyterHub.authenticator_class = 'generic-oauth'
               c.GenericOAuthenticator.client_id = os.environ['OAUTH_CLIENT_ID']
               c.GenericOAuthenticator.client_secret = os.environ['OAUTH_CLIENT_SECRET']
               c.GenericOAuthenticator.oauth_callback_url = 'https://%10$s%7$shub/oauth_callback'
               c.GenericOAuthenticator.logout_redirect_url = 'https://%10$s/.pomerium/sign_out'
               c.GenericOAuthenticator.authorize_url = _oidc['authorization_endpoint']
               c.GenericOAuthenticator.token_url = _oidc['token_endpoint']
               c.GenericOAuthenticator.userdata_url = _oidc['userinfo_endpoint']
               c.GenericOAuthenticator.scope = ['openid', 'email', 'profile']
               c.GenericOAuthenticator.username_claim = 'email'
               c.GenericOAuthenticator.enable_auth_state = True
               # Only a member may log in, by the claim that the identity gives them.
               c.GenericOAuthenticator.allow_all = False
               c.GenericOAuthenticator.manage_groups = True
               c.GenericOAuthenticator.claim_groups_key = %11$s
               c.GenericOAuthenticator.allowed_groups = {%25$s}
               
               # In a project stack a login must be for the project's audience, with the second factor, as the gate requires of its
               # session: the token is the one the token endpoint has just answered, over TLS, so its claims are read without its signature.
               _REQUIRED_AUDIENCE = %26$s
               _REQUIRED_ACR = %27$s
               
               def _claims_of(token):
                   try:
                       payload = (token or '').split('.')[1]
                       return json.loads(base64.urlsafe_b64decode(payload + '=' * (-len(payload) %% 4)))
                   except Exception:
                       return {}
               
               async def _require_project_token(authenticator, handler, auth_model):
                   if not (_REQUIRED_AUDIENCE or _REQUIRED_ACR):
                       return auth_model
                   state = (auth_model or {}).get('auth_state') or {}
                   for name in ('access_token', 'id_token'):
                       claims = _claims_of(state.get(name))
                       audience = claims.get('aud')
                       audiences = [audience] if isinstance(audience, str) else (audience or [])
                       if (_REQUIRED_AUDIENCE and _REQUIRED_AUDIENCE not in audiences) or (_REQUIRED_ACR and claims.get('acr') != _REQUIRED_ACR):
                           raise web.HTTPError(403, 'The token is not of this project, or has no second factor')
                   return auth_model
               c.GenericOAuthenticator.post_auth_hook = _require_project_token
               
               async def _on_spawn(spawner, auth_state):
                   spawner.extra_labels = dict(spawner.extra_labels or {})
                   # Make the user's desktop, and label the pod with their slug so their guac-vnc-<slug> Service selects it.
                   slug = await afon_desktop.provision(spawner.user.name, spawner.namespace, '%8$s',
                                                       '%18$s', '%19$s', %12$d)
                   spawner.extra_labels['%8$s'] = slug
                   # The user's own VNC password, by reference to their Secret, so it is not in the pod's
                   # spec and the hub never reads it.
                   spawner.environment = dict(spawner.environment or {})
                   spawner.environment['JUPYTER_VNC_PASSWORD'] = {
                       'valueFrom': {'secretKeyRef': {'name': '%18$s' + slug, 'key': '%19$s'}}}
                   # Where Gitea is not served outside the cluster, the user's git credential, for it alone.  Without it the notebook still starts.
                   if afon_git.enabled():
                       try:
                           login, secret_name = await afon_git.provision(spawner.user.name, spawner.namespace)
                           spawner.environment.update(afon_git.environment(login, secret_name))
                       except Exception as e:
                           spawner.log.warning('No Git token for %%s: %%s', spawner.user.name, e)
                   # The sub rather than the email, as it is opaque to whoever can read the pod's labels.
                   if _AUDIT_LABELS:
                       sub = ((auth_state or {}).get('oauth_user') or {}).get('sub') or ''
                       if _LABEL_VALUE.fullmatch(sub):
                           spawner.extra_labels['%17$s'] = sub
                       else:
                           spawner.log.warning('No OIDC sub usable as a label for %%s', spawner.user.name)
                   # Inject the user's OIDC token, read by the Spark Connector and Polaris.
                   if auth_state:
                       spawner.environment['OIDC_TOKEN'] = auth_state.get('access_token', '')
                       # And Spark Connect's address with the token in its header, which PySpark connects to when a session is
                       # built with no remote, so that SparkSession.builder.getOrCreate() needs neither.  Only with a token, as
                       # with SPARK_REMOTE set PySpark refuses a local session, and Spark Connect refuses a call with no token.
                       if auth_state.get('access_token'):
                           spawner.environment['SPARK_REMOTE'] = '%24$s' + auth_state['access_token']
                       if auth_state.get('id_token'):
                           spawner.environment['OIDC_ID_TOKEN'] = auth_state['id_token']
               c.Spawner.auth_state_hook = _on_spawn
               """.formatted(
            PROXY_API_SVC, PROXY_API,
            HUB_SVC, HUB_PORT,
            images.afonDesktop(), SINGLEUSER_PORT,
            HUB_BASE_URL, GUACAMOLE_USER,
            issuer, jupyterDomain(),
            pythonString(MemberClaim.of(properties).claim()),
            VNC_PORT,
            URLEncoder.encode(GUACAMOLE_PATH, StandardCharsets.UTF_8),
            SINGLEUSER_LABEL_KEY, SINGLEUSER_LABEL_VALUE,
            pythonDictOf(auditPodLabels(properties)), AUDIT_USER_LABEL,
            VNC_SECRET_PREFIX, VNC_PASSWORD_KEY,
            TRINO_CA_CERT_ENV, TrinoWorkloads.TLS_CA_KEY, TRINO_CA_DIR, TrinoWorkloads.TLS_SECRET_NAME,
            sparkRemoteWithoutToken(), pythonString(MemberClaim.of(properties).value()),
            pythonString(ProjectTrust.of(properties).map(ProjectTrust::audience).orElse("")),
            pythonString(ProjectTrust.of(properties).map(ProjectTrust::acr).orElse(""))) + smokeServiceConfig();
    }

    /**
     * @return the connection string of Spark Connect that the hub puts in a user's pod as {@code SPARK_REMOTE}, but for the user's
     * token, which follows it: Spark Connect takes the token from the header that it names, see SparkConnectGuardInterceptor
     */
    static String sparkRemoteWithoutToken() {
        return SparkWorkloads.SPARK_CONNECT_URL + ";" + Constants.TOKEN_HEADER + "=";
    }

    /**
     * @return whether the hub has the service for the smoke tests: only a TRE that lists smoke members, {@code SMOKE_MEMBER}, has it, so that a TRE that does not, eg
     * a production one, has nothing of the smoke tests in its hub: no service, no token and no role
     */
    private boolean hasSmokeService() {
        return !properties.getValue(AfonProperty.SMOKE_MEMBER, "").isBlank();
    }

    /**
     * @return the lines of the hub's config that make the service for the smoke tests, with a token of its own for the hub's API and a role of only what they need: to read users
     * and to start and stop their servers, and not their auth_state, which holds their OIDC tokens.  Without it the token of a user has to be minted, which the hub keeps for ever
     */
    private String smokeServiceConfig() {
        if (!hasSmokeService()) {
            return "";
        }
        return """
               
               # --- The service for the smoke tests: this TRE lists smoke members.  Its token is in the hub's secret; its role is only to read users and to start and stop their
               #     servers, and not their auth_state, which holds their OIDC tokens. ---
               c.JupyterHub.services = [{'name': '%1$s', 'api_token': os.environ['AFON_SMOKE_API_TOKEN']}]
               c.JupyterHub.load_roles = [{'name': '%1$s', 'scopes': ['servers', 'read:users'], 'services': ['%1$s']}]
               """.formatted(SMOKE_SERVICE);
    }

    /**
     * The labels identifying the workspace to an auditor, one per {@code AUDIT_*} property set.
     */
    static Map<String, String> auditPodLabels(AfonPropertyProvider properties) {
        Map<String, AfonProperty> labelProperties = Map.of(
            "audit/ae-id", AfonProperty.AUDIT_AE_ID,
            "audit/project-id", AfonProperty.AUDIT_PROJECT_ID,
            "audit/commissioning-organization-id", AfonProperty.AUDIT_COMMISSIONING_ORGANIZATION_ID,
            "audit/tre-id", AfonProperty.AUDIT_TRE_ID);
        Map<String, String> labels = new TreeMap<>();
        labelProperties.forEach((label, property) -> {
            String value = properties.getValue(property, "");
            if (value != null && !value.isBlank()) {
                labels.put(label, value);
            }
        });
        return labels;
    }

    /**
     * Renders a Python dict literal body (no braces): {@code 'a': '1', 'b': '2'}.
     */
    private static String pythonDictOf(Map<String, String> entries) {
        return entries.entrySet().stream()
                      .map(e -> "'" + e.getKey() + "': '" + e.getValue() + "'")
                      .reduce((a, b) -> a + ", " + b)
                      .orElse("");
    }

    /**
     * Renders a Python set literal body (no braces): {@code 'a', 'b'}.
     */
    private static String pythonString(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                                         .digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * Exposes the Pomerium MFA gate over HTTPS at both the Jupyter domain and its authenticate
     * hostname ({@code auth.<jupyter>}), sharing one ALB on AWS and a one-hour idle timeout for
     * WebSockets to Guacamole and Jupyter notebooks.  In a project stack, the gate is exposed at the Git domain too, for the members to reach Gitea.
     */
    private void configureHttpsAndDNS() {
        String jupyter = jupyterDomain();
        platform.exposeHttps(new HttpsRoute(
            "jupyter", jupyter, PROXY_SERVICE_NAME, PROXY_PORT, JUPYTER_INGRESS_NAME,
            HealthCheck.onTrafficPort(PomeriumConfig.PING_PATH),
            TLS_SECRET_NAME, true, List.of(), Optional.empty(), List.of(),
            Optional.empty(), Optional.of(JUPYTER_ALB_GROUP), Optional.of(JUPYTER_IDLE_TIMEOUT)));
        platform.exposeHttps(new HttpsRoute(
            "jupyter-auth", "auth." + jupyter, PROXY_SERVICE_NAME, PROXY_PORT, JUPYTER_AUTH_INGRESS_NAME,
            HealthCheck.onTrafficPort(PomeriumConfig.PING_PATH),
            AUTH_TLS_SECRET_NAME, true, List.of(), Optional.empty(), List.of(),
            Optional.of(jupyter), Optional.of(JUPYTER_ALB_GROUP), Optional.of(JUPYTER_IDLE_TIMEOUT)));
        gitDomain().ifPresent(git -> platform.exposeHttps(new HttpsRoute(
            "jupyter-git", git, PROXY_SERVICE_NAME, PROXY_PORT, JUPYTER_GIT_INGRESS_NAME,
            HealthCheck.onTrafficPort(PomeriumConfig.PING_PATH),
            GIT_TLS_SECRET_NAME, true, List.of(), Optional.empty(), List.of(),
            Optional.of(jupyter), Optional.of(JUPYTER_ALB_GROUP), Optional.of(JUPYTER_IDLE_TIMEOUT))));
    }

    /** @return the Git domain that the gate serves: that of a Gitea that is served, else none */
    private Optional<String> gitDomain() {
        return git && GiteaAccess.of(properties).isServed() ? Optional.of(GitDomain.of(jupyterDomain())) : Optional.empty();
    }

    /**
     * What must exist before the hub starts, see the constructor.
     */
    protected List<ITerraformDependable> issuerDependencies() {
        return issuerDependencies;
    }

    /**
     * The Pomerium MFA gate, which waits for the issuer too, as it does OIDC discovery on startup.
     */
    private PomeriumConfig getMFAConfig(List<ITerraformDependable> proxyDeps) {
        List<ITerraformDependable> deps = new ArrayList<>(proxyDeps);
        deps.addAll(issuerDependencies);
        return new PomeriumConfig(
            stack,
            deps,
            images,
            MFA_UPSTREAMS,
            properties.getOidcIssuerUrl(platform.cloud()),
            jupyterDomain(),
            properties.getValue(AfonProperty.OAUTH2_CLIENT_ID),
            properties.getValue(AfonProperty.OAUTH2_CLIENT_SECRET),
            properties.getValue(AfonProperty.POMERIUM_SHARED_SECRET),
            properties.getValue(AfonProperty.POMERIUM_COOKIE_SECRET),
            MemberClaim.of(properties),
            ProjectTrust.of(properties),
            gitDomain());
    }

    /**
     * Public domain JupyterHub is served on; used to build the OIDC callback URL.
     */
    protected String jupyterDomain() {
        return properties.getCloudValue(platform.cloud(), AfonCloudProperty.JUPYTER_DOMAIN_NAME);
    }

    /**
     * OIDC client id for JupyterHub's OAuthenticator (same provider as Pomerium).
     */
    protected String oauthClientId() {
        return properties.getValue(AfonProperty.OAUTH2_CLIENT_ID);
    }

    /**
     * OIDC client secret for JupyterHub's OAuthenticator.
     */
    protected String oauthClientSecret() {
        return properties.getValue(AfonProperty.OAUTH2_CLIENT_SECRET);
    }
}
