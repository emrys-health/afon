package health.emrys.afon.acceptance;

import health.emrys.afon.config.AfonCatalog;
import health.emrys.afon.config.AfonCatalogs;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.AfonUser;
import health.emrys.afon.config.FileUserProvider;
import health.emrys.afon.security.IdentityProvider;
import health.emrys.afon.security.PolarisPrincipalRoles;
import health.emrys.afon.security.keycloak.KeyCloakProvider;
import health.emrys.afon.trino.KeyCloakTrinoServerConfiguration;
import health.emrys.afon.trino.TrinoServerConfiguration;
import org.apache.polaris.core.config.FeatureConfiguration;
import org.slf4j.Logger;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Scanner;
import java.util.Set;

import static health.emrys.afon.acceptance.AcceptanceTestConfig.testConfigIncludes;
import static health.emrys.afon.cdk.DockerImages.*;
import static health.emrys.afon.config.AfonCloud.GCP;
import static health.emrys.afon.config.AfonProperty.*;
import static health.emrys.afon.polaris.PolarisConstants.*;
import static health.emrys.afon.polaris.keycloak.KeyCloakHelper.polarisOidcEnv;
import static health.emrys.afon.security.keycloak.KeyCloakConfigurer.*;
import static java.lang.String.format;
import static org.apache.polaris.core.persistence.bootstrap.RootCredentialsSet.ENVIRONMENT_VARIABLE;
import static org.slf4j.LoggerFactory.getLogger;

public class ContainerHelper {

    private static final Logger logger = getLogger(ContainerHelper.class);

    public static final ContainerHelper instance = new ContainerHelper();

    private static final String GOOGLE_FILE = "/tmp/application_default_credentials.json";

    /**
     * KeyCloak's env var names (Quarkus config), which map to
     * {@link AfonProperty#KEYCLOAK_BOOTSTRAP_ADMIN_USERNAME} and {@link AfonProperty#KEYCLOAK_BOOTSTRAP_ADMIN_PASSWORD}.
     */
    private static final String ENV_KC_BOOTSTRAP_ADMIN_USERNAME = "KC_BOOTSTRAP_ADMIN_USERNAME";
    private static final String ENV_KC_BOOTSTRAP_ADMIN_PASSWORD = "KC_BOOTSTRAP_ADMIN_PASSWORD";

    /**
     * Network alias used by Polaris (running on the same docker network) to reach KeyCloak.
     */
    private static final String KEYCLOAK_ALIAS       = "keycloak";
    public static final  String KEYCLOAK_HOSTNAME    = "localhost";
    public static final  String KEYCLOACK_PROTOCOL   = "http";
    public static final  String POLARIS_NETWORK_HOST = "polaris-service";
    public static final  int    POLARIS_PORT         = 8181;
    public static final  String MAILPIT_ALIAS        = "mailpit";
    public static final  int    MAILPIT_API_PORT     = 8025;
    public static final  int    MAILPIT_SMTP_PORT    = 1025;
    public static final  int    GITEA_PORT           = 3000;
    public static final  String GITEA_ADMIN          = "gitea_admin";
    public static final  String GITEA_ADMIN_PASSWORD = "adm1n-passw0rd";
    /** An account that users.csv made, with the email of a member. */
    public static final  String GITEA_MEMBER         = "will";
    public static final  String GITEA_MEMBER_EMAIL   = "will@emrys.health";

    /**
     * For testing.
     */
    public static void main(String[] args) {
        AfonPropertyProvider properties = AcceptanceTestConfig.instance.getProperties();
        // KeyCloak must be up (and the Polaris realm provisioned) before Polaris starts, as Polaris
        // resolves its OIDC configuration from KeyCloak.
        instance.startKeyCloak(properties);
        instance.startPolaris(properties);
        instance.startTrino(properties);
        instance.startSparkConnect(properties);
        System.out.println("Press enter to continue...");
        Scanner s = new Scanner(System.in);
        s.nextLine();
        logger.info("That's all folks!");
    }

    private final Network network = Network.newNetwork();

    private GenericContainer<?> polaris;
    private GenericContainer<?> trino;
    private GenericContainer<?> sparkConnect;
    private GenericContainer<?> keyCloak;
    private GenericContainer<?> mailpit;
    private GenericContainer<?> gitea;

    private ContainerHelper() {
    }

    /**
     * @return the docker network that the containers of the helper share, which another container joins to reach them by their aliases, eg
     * {@value #MAILPIT_ALIAS}
     */
    public Network network() {
        return network;
    }

    /**
     * Starts a mail server that keeps the emails it is sent, eg the invitations of a KeyCloak, and gives them back by its API.  A KeyCloak on
     * {@link #network()} sends them to {@value #MAILPIT_ALIAS}:{@value #MAILPIT_SMTP_PORT}.
     *
     * @return the container, whose API is at the mapped port {@value #MAILPIT_API_PORT}
     */
    public synchronized GenericContainer<?> startMailpit() {
        if (mailpit == null) {
            mailpit = new GenericContainer<>(MAILPIT_IMAGE)
                .withNetwork(network)
                .withNetworkAliases(MAILPIT_ALIAS)
                .withExposedPorts(MAILPIT_API_PORT, MAILPIT_SMTP_PORT)
                .waitingFor(Wait.forHttp("/api/v1/info").forPort(MAILPIT_API_PORT).forStatusCode(200).withStartupTimeout(Duration.ofMinutes(2)));
            logger.info("Starting Mailpit docker container.");
            mailpit.start();
        }
        return mailpit;
    }

    /**
     * Starts the Gitea that the chart runs, with the settings of {@code GiteaConfig} that its API depends on (no registration, no password form, a repository made
     * by a push), its admin {@value #GITEA_ADMIN} with {@value #GITEA_ADMIN_PASSWORD}, and the account {@value #GITEA_MEMBER} with the email {@value #GITEA_MEMBER_EMAIL},
     * as the {@code users.csv} of a deploy leaves it.
     *
     * @return the container, whose HTTP port is its mapped port {@value #GITEA_PORT}
     */
    public synchronized GenericContainer<?> startGitea() {
        if (gitea == null) {
            gitea = new GenericContainer<>(GITEA_IMAGE)
                .withExposedPorts(GITEA_PORT)
                .withEnv("GITEA__security__INSTALL_LOCK", "true")
                .withEnv("GITEA__service__DISABLE_REGISTRATION", "true")
                .withEnv("GITEA__service__ENABLE_PASSWORD_SIGNIN_FORM", "false")
                .withEnv("GITEA__repository__ENABLE_PUSH_CREATE_USER", "true")
                .waitingFor(Wait.forHttp("/api/healthz").forPort(GITEA_PORT).forStatusCode(200).withStartupTimeout(Duration.ofMinutes(3)));
            logger.info("Starting Gitea docker container.");
            gitea.start();
            createGiteaUser("--admin", GITEA_ADMIN, GITEA_ADMIN_PASSWORD, "admin@example.org");
            createGiteaUser("", GITEA_MEMBER, "0ldpassw0rd", GITEA_MEMBER_EMAIL);
        }
        return gitea;
    }

    private void createGiteaUser(String admin, String username, String password, String email) {
        List<String> command = new java.util.ArrayList<>(List.of("gitea", "admin", "user", "create"));
        if (!admin.isEmpty()) {
            command.add(admin);
        }
        command.addAll(List.of("--username", username, "--password", password, "--email", email, "--must-change-password=false"));
        try {
            org.testcontainers.containers.Container.ExecResult result = gitea.execInContainer(command.toArray(String[]::new));
            if (result.getExitCode() != 0) {
                throw new IllegalStateException("Gitea did not make the user " + username + ": " + result.getStderr() + result.getStdout());
            }
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException("Cannot make the Gitea user " + username, e);
        }
    }

    public synchronized GenericContainer<?> startKeyCloak(AfonPropertyProvider properties) {
        if (keyCloak == null) {
            keyCloak = new GenericContainer<>(KEYCLOAK_IMAGE)
                .withNetwork(network)
                .withNetworkAliases(KEYCLOAK_ALIAS)
                // Declare the port so the HTTP wait strategy can resolve it (the fixed binding below
                // pins the host port to the same number).
                .withExposedPorts(KEYCLOAK_PORT)
                .withCommand("start-dev")
                .waitingFor(Wait.forHttp("/realms/master")
                                .forPort(KEYCLOAK_PORT)
                                .forStatusCode(200)
                                .withStartupTimeout(Duration.ofMinutes(3)));
            keycloakConfigForTests(properties).entrySet().forEach(entry ->
                    keyCloak.withEnv(entry.getKey(), entry.getValue())
            );
            // Fixed binding so the host-side KeyCloakProvider can reach it at localhost:8080.
            keyCloak.setPortBindings(List.of(KEYCLOAK_PORT + ":" + KEYCLOAK_PORT));
            logger.info("Starting KeyCloak docker container. This usually takes about 20s, longer if " +
                            "it's downloading the image.");
            keyCloak.start();
            // Provision the realm, client and user/password that Polaris will trust.
            properties.setValue(OIDC_DOMAIN_NAME, KEYCLOAK_HOSTNAME);
            IdentityProvider identityProvider = new KeyCloakProvider(properties);
            identityProvider
                .registerPolarisUser(new FileUserProvider().getConfiguredUser(properties));
            // As ConfigureUsersMain does: the admin is a client and not a user, with the one role that Polaris' bootstrap grants it.
            try {
                identityProvider.createConfidentialClient(identityProvider.adminToken(), KEYCLOAK_REALM,
                                                          properties.getValue(POLARIS_ID), properties.getValue(POLARIS_SECRET));
            } catch (IOException e) {
                throw new RuntimeException("Cannot create the Polaris admin client", e);
            }
            identityProvider.ensureClientPrincipalRole(properties.getValue(POLARIS_ID), PolarisPrincipalRoles.SERVICE_ADMIN);
        }
        return keyCloak;
    }


    private Map<String, String> keycloakConfigForTests(AfonPropertyProvider properties) {
        Map<String, String> config = new HashMap<>();
        config.put(ENV_KC_BOOTSTRAP_ADMIN_USERNAME, properties.getValue(KEYCLOAK_BOOTSTRAP_ADMIN_USERNAME));
        config.put(ENV_KC_BOOTSTRAP_ADMIN_PASSWORD, properties.getValue(KEYCLOAK_BOOTSTRAP_ADMIN_PASSWORD));
        config.put("KC_HTTP_ENABLED", "true");
        // Run KeyCloak at DEBUG level to aid diagnosing OIDC/token issues.
        config.put("KC_LOG_LEVEL", "DEBUG");
        // Issuer is left dynamic (stamped from the request host) so host-side callers can use
        // 'localhost' with no /etc/hosts entry. Polaris tolerates the resulting issuer-host
        // difference via quarkus.oidc.token.issuer=any (see KeyCloakHelper#polarisOidcEnv);
        // the token signature is still validated. For production, pin KC_HOSTNAME instead.
        config.put("KC_HOSTNAME_STRICT", "false");
        return config;
    }

    public synchronized void startSparkConnect(AfonPropertyProvider properties) {
        if (sparkConnect == null) {
            sparkConnect = new GenericContainer<>(SPARK_IMAGE);
            // Like the deployed server, it registers no catalogs: clients bring their own, with an OIDC token.
            String logging = "-Dlog4j2.logger.grpc.name=io.grpc -Dlog4j2.logger.grpc.level=DEBUG -Dlog4j2.logger" +
                ".netty.name=io.grpc.netty -Dlog4j2.logger.netty.level=TRACE";
            String envString = "-Dspark.master=local[4]"
                + " -Dspark.connect.grpc.interceptor.classes=org.apache.spark.sql.connect.service" +
                ".LoggingInterceptor"
                + " " + logging;
            sparkConnect.withEnv("spark.driver.extraJavaOptions", logging);
            sparkConnect.withEnv("LOG4J_LOGGER_IO_GRPC", "DEBUG");
            sparkConnect.withEnv("LOG4J_LOGGER_ORG_APACHE_SPARK_SQL_CONNECT", "DEBUG");
            sparkConnect.withEnv("LOG4J_LOGGER_IO_GRPC_NETTY", "TRACE");
            logger.info("Spark connect env: {}", envString);

            sparkConnect.withEnv("SPARK_SUBMIT_OPTS", envString);
            sparkConnect.setNetworkMode("host");
            sparkConnect.start();
        }
    }

    public synchronized GenericContainer<?> startPolaris(AfonPropertyProvider properties) {
        if (polaris == null) {
            String polarisId = properties.getValue(POLARIS_ID);
            String polarisSecret = properties.getValue(POLARIS_SECRET);
            polaris = new GenericContainer<>(POLARIS_IMAGE)
                    // Same network as KeyCloak so Polaris can reach it via the KEYCLOAK_ALIAS host name.
                    .withNetwork(network)
                    // Declare the ports so the HTTP wait strategy can resolve them (the fixed bindings
                    // below pin the host ports to the same numbers).
                    .withExposedPorts(POLARIS_PORT, 8182, DEBUG_PORT)
                    .withCommand("sh", "-c", POLARIS_CMD)
                    .withNetworkAliases(POLARIS_NETWORK_HOST)
                    .withEnv("polaris.features." + FeatureConfiguration.ALLOW_OVERLAPPING_CATALOG_URLS.key(), "true") // you don't want this in prod but very useful for tests
                    .withEnv(ENVIRONMENT_VARIABLE, format("POLARIS,%s,%s", polarisId, polarisSecret))
                    // GCP
                    .withEnv("GOOGLE_APPLICATION_CREDENTIALS", GOOGLE_FILE)
                    .waitingFor(Wait.forHttp("/q/health").forPort(8182).forStatusCode(200));
            getPolarisProperties().forEach((property, envName) -> {
                polaris.withEnv(envName, properties.getValue(property));
            });
            // Make Polaris authenticate against KeyCloak (OIDC) instead of its internal token store.
            AfonUser user = new FileUserProvider().getConfiguredUser(properties);
            polarisOidcEnv(
                    internalRealmUrl(KEYCLOAK_ALIAS, KEYCLOACK_PROTOCOL),
                    "any").forEach(polaris::withEnv);
            Map.of(
                            "QUARKUS_LOG_CATEGORY__ORG_APACHE_POLARIS_SERVICE_CATALOG_API__LEVEL", "DEBUG",
                            "QUARKUS_LOG_CATEGORY__ORG_APACHE_POLARIS_SERVICE__LEVEL", "DEBUG",
                            "QUARKUS_LOG_CATEGORY__ORG_APACHE_POLARIS_SERVICE_EXCEPTION__LEVEL", "DEBUG",
                            "QUARKUS_LOG_CATEGORY__IO_QUARKUS_HTTP_ACCESS_LOG__LEVEL", "DEBUG"
                    )
                    .entrySet()
                    .forEach(x -> polaris.withEnv(x.getKey(), x.getValue()));

            polaris.setPortBindings(List.of("8181:8181", "8182:8182", DEBUG_PORT + ":" + DEBUG_PORT));
            logger.info("Starting Polaris docker container. This usually takes about 10s, longer if it's downloading " +
                    "the image.");
            polaris.start();
            if ( testConfigIncludes(GCP) ){
                polaris.copyFileToContainer(
                        Transferable.of(properties.getValue(GOOGLE_APPLICATION_CREDENTIALS).getBytes()),
                        GOOGLE_FILE);
            }
        }
        return polaris;
    }

    public synchronized void startTrino(AfonPropertyProvider properties) {
        if (trino == null) {
            try {
                trino = new GenericContainer<>("trinodb/trino@sha256:5b5e0a97f599a30a2e23c7c7061e4e4d546a914b4fad2a2a002998140ceb4006");
                String catalogPath    = "/etc/trino/catalog";
                trino.withCopyToContainer(
                    Transferable.of(trinoConfigPropertiesText().getBytes()), "/etc/trino/config.properties");
                trino.withEnv(TrinoServerConfiguration.CREDENTIAL_ENV, trinoServerConfiguration(properties).credential());
                trino.setPortBindings(List.of("8090:8090"));
                trino.withNetwork(network);
//                trino.withLogConsumer(new Slf4jLogConsumer(logger));
                trino.start();
                AfonCatalogs afonCatalogs = new AfonCatalogs(properties);
                for (AfonCatalog catalog : Set.of(afonCatalogs.awsTrino(), afonCatalogs.aws(), afonCatalogs.gcp(), afonCatalogs.azure())) {
                    String containerDestination = format("%s/%s.properties", catalogPath, catalog);
                    logger.info("Copying config file to container: {}", containerDestination);
                    trino.copyFileToContainer(
                        Transferable.of(trinoLocalConfig(properties, catalog.toString()).getBytes()),
                        containerDestination);
                }
                logger.info("Started Trino with container ID: {}", trino.getContainerId());
            } catch (Exception e) {
                throw new RuntimeException("Cannot start Trino container", e);
            }
        }
    }

    public static Properties trinoConfigProperties() {
        Properties props = new Properties();
        props.setProperty("coordinator", "true");
        props.setProperty("node-scheduler.include-coordinator", "true");
        // Port 8090 (not Trino's usual 8080): in the acceptance test Trino runs in host network mode
        // alongside KeyCloak, which occupies host port 8080.
        props.setProperty("http-server.http.port", "8090");
        props.setProperty("discovery.uri", "http://127.0.0.1:8090");
        // This forces Trino to talk to itself over localhost instead of your LAN IP
        props.setProperty("node.internal-address", "127.0.0.1");
        return props;
    }

    private static String trinoConfigPropertiesText() {
        StringBuilder text = new StringBuilder();
        trinoConfigProperties().forEach((k, v) -> text.append(k).append('=').append(v).append('\n'));
        return text.toString();
    }

    public static String trinoLocalConfig(
        AfonPropertyProvider properties,
        String catalog) {
        return trinoServerConfiguration(properties).catalogProperties(catalog);
    }

    private static TrinoServerConfiguration trinoServerConfiguration(AfonPropertyProvider properties) {
        String polarisDomainName = "http://" + POLARIS_NETWORK_HOST + ":" + POLARIS_PORT;
        String keyCloakUrl       = tokenEndpoint(KEYCLOAK_ALIAS, KEYCLOACK_PROTOCOL);
        logger.info("Trino sees Polaris as {} and KeyCloak as {}", polarisDomainName, keyCloakUrl);
        return new KeyCloakTrinoServerConfiguration(
                properties, new FileUserProvider(), polarisDomainName,
                // Trino runs in host network mode, so it reaches KeyCloak on the host at localhost:8080.
            keyCloakUrl
        );
    }

}
