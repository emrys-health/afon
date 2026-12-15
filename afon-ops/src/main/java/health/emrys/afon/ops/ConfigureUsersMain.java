package health.emrys.afon.ops;

import health.emrys.afon.config.*;
import health.emrys.afon.project.ProjectStackUserProvider;
import health.emrys.afon.ops.config.OpsPropertyProvider;
import health.emrys.afon.ops.project.TreMembers;
import health.emrys.afon.polaris.catalogs.IncorrectConfigException;
import health.emrys.afon.polaris.config.PolarisEndpoint;
import health.emrys.afon.polaris.config.PolarisUserManager;
import health.emrys.afon.security.IdentityProvider;
import health.emrys.afon.security.IdentityProvider.RedirectStrategy;
import health.emrys.afon.security.PolarisPrincipalRoles;
import health.emrys.afon.security.PolarisPrincipalRoles;
import health.emrys.afon.security.keycloak.KeyCloakProvider;
import org.apache.hc.core5.http.HttpResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static health.emrys.afon.config.AfonProperty.*;
import static health.emrys.afon.security.keycloak.KeyCloakConfigurer.KEYCLOAK_REALM;

public class ConfigureUsersMain {

    private static final Logger logger = LoggerFactory.getLogger(ConfigureUsersMain.class);

    private final AfonUserProvider userProvider;
    private final AfonPropertyProvider propertyProvider;
    private final IdentityProvider identityProvider;
    private final TreMembers treMembers;
    private PolarisUserManager polarisUsers;

    public ConfigureUsersMain(AfonUserProvider userProvider, AfonPropertyProvider propertyProvider) {
        this(userProvider, propertyProvider, (String) null);
    }

    /**
     * @param keycloakEndpoint where KeyCloak is reached, eg {@code localhost:<port>} of a port-forward to its pod, as its ingress may
     *                         not admit this machine to its admin API, or {@code null} for its OIDC domain name
     */
    public ConfigureUsersMain(AfonUserProvider userProvider, AfonPropertyProvider propertyProvider, String keycloakEndpoint) {
        this.userProvider     = userProvider;
        this.propertyProvider = propertyProvider;
        this.identityProvider = new KeyCloakProvider(propertyProvider, keycloakEndpoint);
        this.treMembers       = TreMembers.ofConfig();
    }

    ConfigureUsersMain(AfonUserProvider userProvider, AfonPropertyProvider propertyProvider, IdentityProvider identityProvider) {
        this(userProvider, propertyProvider, identityProvider, (projectStack, members, removed) -> { });
    }

    ConfigureUsersMain(AfonUserProvider userProvider, AfonPropertyProvider propertyProvider, IdentityProvider identityProvider, TreMembers.Cluster cluster) {
        this.userProvider     = userProvider;
        this.propertyProvider = propertyProvider;
        this.identityProvider = identityProvider;
        this.treMembers       = new TreMembers(cluster);
    }

    /** The argument giving where KeyCloak is reached, eg {@code --keycloak-endpoint=localhost:54321}. */
    public static final String KEYCLOAK_ENDPOINT_ARG = "--keycloak-endpoint=";
    /** The argument leaving the Jupyter browser client to the stacks that deploy Jupyter: their setup registers it, see {@link #JUPYTER_CLIENT_ONLY_ARG}. */
    public static final String OIDC_USERS_ONLY_ARG = "--oidc-users-only";
    /**
     * The argument registering only the Jupyter browser client, which the setup of a stack deploying Jupyter does: the client is the cloud's, one per
     * KeyCloak, so a stack that does not deploy Jupyter, eg the Polaris-only and KeyCloak-only ones, must not register, ie overwrite, it.
     */
    public static final String JUPYTER_CLIENT_ONLY_ARG = "--jupyter-client-only";

    /**
     * Provisions the realm, the {@link AfonProperty#POLARIS_ID} bootstrap client, and each
     * configured user's account/confidential client. Independent of any Jupyter domain, so this
     * runs regardless of whether browser (Jupyter) access is configured for the cloud - headless
     * clients (Spark, Trino) only need this.
     */
    public List<HttpResponse> configureOidcUsers() throws IOException {
        logger.info("Configuring OIDC users");
        List<HttpResponse> responses = new ArrayList<>();
        String adminToken = identityProvider.adminToken();
        responses.add(identityProvider.createRealm(adminToken, KEYCLOAK_REALM));
        // The realm's MFA is part of realm convergence, not of Jupyter client registration: without this,
        // a deploy whose cloud properties omit <CLOUD>_JUPYTER_DOMAIN_NAME (supported for headless Spark/Trino
        // clients) would finish with the realm still bound to KeyCloak's conditional-OTP browser flow and
        // admin-cli accepting direct grants, so one user password would yield a realm-signed access token.
        responses.addAll(identityProvider.configureMfa());
        if (isSet(OIDC_PROJECT_CLAIM)) {
            // the identity of a project stack's TRE is shared: its users are the members, made by manage-identity with their own passwords, and the admins of the env's
            // users.csv are not the project stack's to make there, nor to give the password of that file again.  Nor is its Polaris admin client, POLARIS_ID, which
            // manage-identity create makes with the project stack, so that the TRE's setup does not change a client of the shared identity
            logger.info("Leaving the users and the Polaris admin client {} of the central identity to it: the admins of users.csv are not made, nor their passwords set, for a project stack's TRE",
                        propertyProvider.getValue(POLARIS_ID, ""));
            return responses;
        }
        // POLARIS_ID/POLARIS_SECRET (e.g. "root") is not one of userProvider's human users - it's the
        // service client that catalog creation and Spark authenticate as via client_credentials once
        // Polaris defers OAuth to KeyCloak (KeyCloakPolarisRestClient).  A Data Provider's is its own, see ProjectStack#polarisAdminClient.
        // It doesn't exist on a fresh KeyCloak database.
        responses.add(identityProvider.createConfidentialClient(
                adminToken, KEYCLOAK_REALM,
                propertyProvider.getValue(POLARIS_ID), propertyProvider.getValue(POLARIS_SECRET)));
        // whatever its id, it is the principal that Polaris is bootstrapped with: a Data Provider's client is its own, see ProjectStack#polarisAdminClient
        identityProvider.ensureClientPrincipal(propertyProvider.getValue(POLARIS_ID), PolarisPrincipalRoles.SERVICE_ADMIN);
        // Polaris 1.9 activates the principal roles that the token names, and none when it names none, as 1.6 did not: without this, root has no service_admin
        identityProvider.ensureAllPrincipalRoles(propertyProvider.getValue(POLARIS_ID));
        trustTheAdminClientAtTheDataProvider();
        if (isSet(OIDC_PROJECT_CLAIM)) {
            // the identity of a project stack's TRE is shared: its users are the members, made by manage-identity with their own passwords, and the admins of the env's
            // users.csv are not the project stack's to make there, nor to give the password of that file again
            logger.info("Leaving the users of the central identity to it: the admins of users.csv are not made, nor their passwords set, for a project stack's TRE");
            return responses;
        }
        for (AfonUser user : userProvider.getAdmins()) {
            responses.add(identityProvider.createUser(adminToken, KEYCLOAK_REALM, user));
            if (user.username().equals(propertyProvider.getValue(USER_ID))) {
                responses.add(identityProvider.createConfidentialClient(adminToken, KEYCLOAK_REALM, user.username(), user.password()));
                identityProvider.ensureClientPrincipalRole(user.username(), PolarisPrincipalRoles.ofUser(user.username()));
            }
        }
        return responses;
    }

    /**
     * The Polaris of a Data Provider, which has an audience and an {@code acr} that it requires of every token, would refuse its own admin client, which
     * makes its catalogs and has no second factor: so the tokens of {@link AfonProperty#POLARIS_ID} carry them, and its principal role in the project claim.  No client that a person signs in with is given them: their
     * tokens have the {@code acr} of their login.
     */
    private void trustTheAdminClientAtTheDataProvider() {
        if (!isSet(OIDC_AUDIENCE) || !isSet(OIDC_ACR)) {
            return;
        }
        String client = propertyProvider.getValue(POLARIS_ID);
        identityProvider.ensureClientAudience(client, propertyProvider.getValue(OIDC_AUDIENCE));
        identityProvider.ensureClientAcr(client, propertyProvider.getValue(OIDC_ACR));
        identityProvider.ensureClientProjectClaimRole(client, PolarisPrincipalRoles.SERVICE_ADMIN);
    }

    /** The config template has the keys of a project stack's, empty, so that a key alone is not a Data Provider. */
    private boolean isSet(AfonProperty property) {
        return propertyProvider.hasProperty(property) && !propertyProvider.getValue(property).isBlank();
    }

    /**
     * Registers the browser client used for interactive (Jupyter) logins, and configures MFA on the
     * realm's browser flow. Requires {@link #configureOidcUsers()} to have already created the realm
     * and the users who must be able to pass through the MFA flow.
     */
    public List<HttpResponse> configureJupyterClient(String jupyterDomain) throws IOException {
        List<HttpResponse> responses = new ArrayList<>(registerJupyterClient(jupyterDomain));
        // configure MFA so that the realm is only bound to its MFA flows,
        // once the users who must pass through them exist
        responses.addAll(identityProvider.configureMfa());
        return responses;
    }

    /**
     * What registering the browser client does to the redirect URIs of an existing one: {@link AfonProperty#OIDC_REDIRECT_STRATEGY}.
     *
     * @throws IllegalArgumentException if it is not one that is known
     */
    RedirectStrategy redirectStrategy() {
        try {
            return RedirectStrategy.parse(propertyProvider.getValue(OIDC_REDIRECT_STRATEGY, ""));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(OIDC_REDIRECT_STRATEGY + ": " + e.getMessage(), e);
        }
    }

    /**
     * Registers the browser client used for interactive (Jupyter) logins at the Jupyter domain, with the callbacks of that domain: an existing
     * client has its redirect URIs replaced, or, with {@link #redirectStrategy()} merge, added to.
     *
     * @throws RuntimeException if the client could not be created or updated, as nobody could then log in to Jupyter
     */
    public List<HttpResponse> registerJupyterClient(String jupyterDomain) throws IOException {
        logger.info("Configuring browser client for jupyter domain {}", jupyterDomain);
        List<HttpResponse> responses = new ArrayList<>();
        if (isSet(OIDC_PROJECT_CLAIM)) {
            // a project stack's TRE signs in with the client of the project stack, which the central identity makes when the project stack is made in it (manage-identity create), with
            // the project stack's flow, audiences and claims: registering a browser client of that id would overwrite it with a plain one
            logger.info("Leaving the client {} to the identity of the project stack, which makes it", propertyProvider.getValue(OAUTH2_CLIENT_ID, ""));
        } else {
            responses.addAll(identityProvider.registerBrowserClient(
                    propertyProvider.getValue(OAUTH2_CLIENT_ID),
                    propertyProvider.getValue(OAUTH2_CLIENT_SECRET),
                    KeyCloakProvider.callbackURIs(jupyterDomain),
                    redirectStrategy()));
            identityProvider.ensureMembers(propertyProvider.getValue(OAUTH2_CLIENT_ID));
            treMembers.syncEnv(identityProvider, userProvider, System.out, System.err);
        }
        return responses;
    }

    public List<HttpResponse> configurePolarisUsers(String catalogName) throws IncorrectConfigException, IOException {
        if (isSet(OIDC_PROJECT_CLAIM)) {
            // the Polaris of a project stack's TRE is administered by the project stack's own admin client, not by principals made from the admins of users.csv
            logger.info("Making no Polaris principal of the admins of users.csv on catalog {}: the project stack's Polaris is administered by {}", catalogName,
                        propertyProvider.getValue(POLARIS_ID, ""));
            return List.of();
        }
        logger.info("Configuring Polaris users on catalog {}", catalogName);
        return polarisUsers().configureUsers(catalogName, userProvider);
    }

    /**
     * Configures the Polaris users on every catalog of the cloud.
     *
     * @param endpoint where Polaris is reached, eg of a port-forward to its pod, or {@code null} for its domain name
     */
    public void configureAllPolarisUsers(AfonCloud cloud, String endpoint) throws IncorrectConfigException, IOException {
        propertyProvider.setValue(POLARIS_ENDPOINT, endpoint != null ? endpoint : new PolarisEndpoint(cloud, propertyProvider).getEndpoint());
        // Not glue: "all" never included it, and createAllCatalogs no longer creates it.
        for (AfonCatalog catalog : new AfonCatalogs(propertyProvider).allExcluding("glue")) {
            configurePolarisUsers(catalog.toString());
        }
    }

    /**
     * Created on first use, as it requires the {@link AfonProperty#POLARIS_ENDPOINT}, which configuring
     * OIDC users doesn't, eg when setting up a KeyCloak-only stack, with no Polaris.
     */
    private PolarisUserManager polarisUsers() {
        if (polarisUsers == null) {
            polarisUsers = new PolarisUserManager(propertyProvider);
        }
        return polarisUsers;
    }

    /**
     * With one argument (cloud), configures OIDC users and the Jupyter browser client if the cloud
     * has a Jupyter domain - cloud-scoped, meant to run once per cloud, and before any catalog
     * exists: this is what creates the KeyCloak realm and each user's confidential client (e.g.
     * "root"), which catalog creation itself authenticates as once Polaris defers OAuth to KeyCloak.
     * With one argument (cloud), configures OIDC users, the Jupyter browser client if the cloud has
     * a Jupyter domain, and Polaris users on every catalog - all cloud-scoped, meant to run once per
     * cloud.
     * With two arguments (cloud, catalog-name), configures Polaris users for that single catalog -
     * catalog-scoped, meant to run once per catalog, e.g. to pick up a catalog created after the
     * cloud was last configured.
     * Either may be followed by {@code --keycloak-endpoint=<host:port>}, eg of a port-forward to the KeyCloak pod, to reach KeyCloak
     * there rather than at its OIDC domain name.
     */
    public static void main(String[] allArgs) {
        String keycloakEndpoint = Arrays.stream(allArgs)
                                        .filter(arg -> arg.startsWith(KEYCLOAK_ENDPOINT_ARG))
                                        .map(arg -> arg.substring(KEYCLOAK_ENDPOINT_ARG.length()).trim())
                                        .filter(endpoint -> !endpoint.isEmpty())
                                        .reduce((first, last) -> last)
                                        .orElse(null);
        boolean oidcUsersOnly     = Arrays.asList(allArgs).contains(OIDC_USERS_ONLY_ARG);
        boolean jupyterClientOnly = Arrays.asList(allArgs).contains(JUPYTER_CLIENT_ONLY_ARG);
        if (oidcUsersOnly && jupyterClientOnly) {
            throw new IllegalArgumentException(OIDC_USERS_ONLY_ARG + " and " + JUPYTER_CLIENT_ONLY_ARG + " exclude each other");
        }
        String[] args = Arrays.stream(allArgs)
                              .filter(arg -> !arg.startsWith(KEYCLOAK_ENDPOINT_ARG) && !arg.equals(OIDC_USERS_ONLY_ARG) && !arg.equals(JUPYTER_CLIENT_ONLY_ARG))
                              .toArray(String[]::new);

        if (args.length != 1 && args.length != 2) {
            System.out.printf("%s requires arguments: cloud", ConfigureUsersMain.class.getSimpleName());
            System.out.printf("%s requires arguments: cloud catalog-name", ConfigureUsersMain.class.getSimpleName());
            System.out.printf("   use catalog-name='all' to populate all catalogs for cloud");
            throw new IllegalArgumentException();
        }
        String cloudName   = args[0];
        String catalogName = args.length == 2 ? args[1] : null;

        AfonCloud cloud = AfonCloud.valueOf(cloudName.toUpperCase());
        var    userProvider     = ProjectStackUserProvider.forActiveConfig();
        // as seen by the cloud, whose KeyCloak it configures and whose Polaris it calls
        AfonPropertyProvider propertyProvider = new OpsPropertyProvider().forCloud(cloud);
        var app = new ConfigureUsersMain(userProvider, propertyProvider, keycloakEndpoint);

        if (catalogName == null) {
            if (!oidcUsersOnly) {
                app.redirectStrategy(); // fails at once if it is not one that is known, before anything is done
            }
            if (!jupyterClientOnly) {
                try {
                    app.configureOidcUsers();
                    Thread.sleep(1000L); // yuck! But KeyCloak appears to asynchronously register users
                } catch (Exception e) {
                    logger.error("Failed to configure OIDC users {}: {}",
                            userProvider.getUserNames(), e.getMessage(), e);
                    throw new RuntimeException(e);
                }
            }

            String jupyterDomain = jupyterDomain(cloud, propertyProvider);
            if (jupyterClientOnly && jupyterDomain == null) {
                throw new IllegalStateException(cloud.name() + "_JUPYTER_DOMAIN_NAME is not set, so there is no Jupyter browser client to register");
            }
            if (jupyterDomain != null) {
                try {
                    if (jupyterClientOnly) {
                        app.registerJupyterClient(jupyterDomain);
                    } else if (oidcUsersOnly) {
                        // the realm's MFA is the KeyCloak's, not the Jupyter stack's, as it is for the users
                        app.identityProvider.configureMfa();
                    } else {
                        app.configureJupyterClient(jupyterDomain);
                    }
                } catch (Exception e) {
                    logger.error("Failed to configure Jupyter client for jupyter domain {}: {}",
                            jupyterDomain, e.getMessage(), e);
                    throw new RuntimeException(e);
                }
            }
        } else {
            try {
                // Only the Polaris users need the Polaris endpoint, the OIDC users don't
                // the endpoint of the cloud's Polaris, unless given, eg of a port-forward to its pod
                String endpoint = System.getProperty(POLARIS_ENDPOINT.getName());
                if (catalogName.equalsIgnoreCase("all")) {
                    app.configureAllPolarisUsers(cloud, endpoint);
                } else {
                    propertyProvider.setValue(POLARIS_ENDPOINT, endpoint != null ? endpoint : new PolarisEndpoint(cloud, propertyProvider).getEndpoint());
                    app.configurePolarisUsers(catalogName);
                }
            } catch (Exception e) {
                logger.error("Failed to configure Polaris users {}: {}",
                        userProvider.getUserNames(), e.getMessage(), e);
                throw new RuntimeException(e);
            }
        }
    }

    /**
     * The Jupyter domain of the cloud, or {@code null} if none is configured, as not every stack
     * deploys Jupyter, eg the Polaris-only and KeyCloak-only stacks, in which case there is no
     * Jupyter browser client to register.
     */
    private static String jupyterDomain(AfonCloud cloud, AfonPropertyProvider propertyProvider) {
        String jupyterDomain;
        switch (cloud) {
            case AWS:
                jupyterDomain = propertyProvider.getValue(AWS_JUPYTER_DOMAIN_NAME, null);
                break;
            case AZURE:
                jupyterDomain = propertyProvider.getValue(AZURE_JUPYTER_DOMAIN_NAME, null);
                break;
            case GCP:
                jupyterDomain = propertyProvider.getValue(GCP_JUPYTER_DOMAIN_NAME, null);
                break;
            default:
                throw new IllegalArgumentException("Unknown cloud: " + cloud);
        }
        return jupyterDomain;
    }


}
