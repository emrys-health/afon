package health.emrys.afon.cdk.configs;

import health.emrys.afon.cdk.CloudProvider;
import health.emrys.afon.cdk.CdkUtils;
import health.emrys.afon.cdk.CloudPlatform;
import health.emrys.afon.cdk.DockerImageResolver;
import io.cdktn.cdktn.ITerraformDependable;
import io.cdktn.providers.helm.provider.HelmProvider;
import io.cdktn.providers.helm.release.Release;
import io.cdktn.providers.kubernetes.secret.Secret;
import io.cdktn.providers.kubernetes.secret.SecretMetadata;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonCloudProperty;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.GiteaAccess;
import health.emrys.afon.config.AfonUser;
import health.emrys.afon.config.AfonUserProvider;
import org.jspecify.annotations.NonNull;
import software.constructs.Construct;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static health.emrys.afon.config.AfonProperty.*;

/**
 * Deploys Gitea via its official Helm chart, keeping its metadata (users, repositories, issues, pull requests...) in
 * a Postgres database and its blobs in the object storage of the configured {@link AfonCloud}: S3 on AWS, GCS on GCP
 * and Blob Storage on Azure.
 *
 * <p>Gitea serves git itself from a filesystem, so the bare repositories stay on a persistent volume: one that
 * outlives the cluster where the platform has them, see {@link CloudPlatform#retainedVolumeClaim}, else the chart's,
 * which goes with the cluster.  What
 * Gitea can put in object storage - LFS objects, attachments, packages, avatars, repository archives and Actions
 * logs and artifacts - goes under {@code gitea/<cluster>/} of the cloud's bucket, so that the stacks sharing a bucket
 * keep theirs apart.  The database, the bucket's path and the volume are all named after the same cluster name,
 * eg {@code full-emrys-cluster}, so that a cluster of the same name finds all three again.
 *
 * <p>The database {@code gitea_<cloud>_<cluster>} is created, if absent, by an init container of the Gitea pod; Gitea then
 * creates and migrates its own schema.  The chart's bundled Postgres and Valkey are disabled: being a single replica,
 * Gitea keeps its sessions and cache in memory and its queues on its volume.
 *
 * <p>Every start, after the chart has migrated the database and created the admin, an init container creates the
 * users of {@code users.csv} that Gitea does not have, and sets the passwords of those it has to theirs.  Users
 * removed from {@code users.csv} are left in Gitea, with their repositories.
 *
 * <p>With {@link GiteaAccess#TOKEN} no user of {@code users.csv} is created either: the hub makes a member's account and token when their notebook starts.
 *
 * <p>With {@link GiteaAccess#OIDC}, the default of a project stack, see {@link GiteaSignIn}, members sign in through the central identity instead: no user of {@code users.csv} is created, and
 * neither the password form nor basic authentication with a password is taken, so only personal access tokens, which a member makes once signed in,
 * are, eg for git over HTTP.  Gitea creates a member's account on their first sign-in, and never links a sign-in to an account that is already there.
 *
 * <p>Requires properties:
 * <ul>
 *     <li>{@code GITEA_DB_HOST}, {@code GITEA_DB_USERNAME}, {@code GITEA_DB_PASSWORD}</li>
 *     <li>optionally {@code GITEA_DB_SSL_MODE}, defaulting to {@code require}</li>
 *     <li>optionally {@code GITEA_STORAGE_SIZE}, the size of the repositories' volume, defaulting to {@code 10Gi}</li>
 *     <li>{@code GITEA_ADMIN_USERNAME}, {@code GITEA_ADMIN_PASSWORD}</li>
 *     <li>{@code GITEA_ACCESS}, optionally, see {@link GiteaAccess}; with {@code oidc}: {@code OIDC_GIT_AUDIENCE}, {@code OIDC_GIT_CLIENT_SECRET}, the OIDC issuer and {@code <CLOUD>_JUPYTER_DOMAIN_NAME}</li>
 *     <li>AWS: {@code AWS_GITEA_BUCKET}, {@code AWS_REGION}, {@code AWS_ACCESS_KEY_ID}, {@code AWS_SECRET_ACCESS_KEY}</li>
 *     <li>GCP: {@code GCP_GITEA_BUCKET}, {@code GCP_REGION}, {@code GCP_HMAC_ACCESS_ID}, {@code GCP_HMAC_SECRET}</li>
 *     <li>Azure: {@code AZURE_GITEA_BUCKET} (a container), {@code AZURE_CONNECTION_STRING}</li>
 * </ul>
 */
public class GiteaConfig {

    static final         String SECRET_NAME = "gitea-secrets";
    /** The labels the chart's Services select Gitea's pod on. */
    public static final  Map<String, String> POD_LABELS = Map.of("app.kubernetes.io/name", "gitea",
                                                                 "app.kubernetes.io/instance", "gitea");
    /** The ports of the pod, which its Services, eg {@code gitea-http:3000}, target: the chart's defaults. */
    public static final  String HTTP_PORT = "3000";
    public static final  String SSH_PORT  = "2222";
    private static final String CHART_FILE  = "gitea-12.7.0.tgz";
    /** The image the chart runs, by its appVersion, which must be kept in step with {@link #CHART_FILE}: see {@code docker-images.yaml}. */
    /** Gitea requires an email, which {@code users.csv} does not; Gitea's own placeholder domain. */
    private static final String NO_EMAIL_DOMAIN = "noreply.localhost";
    private static final int    DB_PORT     = 5432;
    /**
     * Gitea's default minimum length of a password, which it enforces on the users it creates, the admin too: its
     * {@code create-users} init container fails otherwise, so the pod never starts and the release times out.
     */
    static final         int    MIN_PASSWORD_LENGTH = 8;

    /**
     * Keys of {@link #SECRET_NAME}: the admin's, as the chart expects them, then app.ini sections, then Postgres'.
     */
    private static final String ADMIN_USERNAME_KEY   = "username";
    private static final String ADMIN_PASSWORD_KEY   = "password";
    private static final String DATABASE_SECTION_KEY = "database";
    private static final String STORAGE_SECTION_KEY  = "storage";
    private static final String DB_PASSWORD_KEY      = "db-password";
    private static final String USERS_KEY            = "users";
    /** The keys of the Git client, as the chart's {@code oauth} entries take them from an existing secret. */
    private static final String OAUTH_ID_KEY         = "key";
    private static final String OAUTH_SECRET_KEY     = "secret";
    /** The name of the authentication source, which the Git client's redirect URI names. */
    static final String         AUTH_NAME            = "keycloak";

    private final AfonPropertyProvider properties;
    private final AfonUserProvider     users;
    private final AfonCloud            cloud;
    private final String               clusterName;
    private final DockerImageResolver  images;

    /**
     * @param users       the users Gitea is given, from {@code users.csv}
     * @param clusterName the name of the cluster, eg {@code full-emrys-cluster}, see {@link CloudPlatform#clusterName()}
     */
    public GiteaConfig(@NonNull AfonPropertyProvider properties,
                       @NonNull AfonUserProvider users,
                       @NonNull AfonCloud cloud,
                       @NonNull String clusterName,
                       @NonNull DockerImageResolver images) {
        this.images      = images;
        this.properties  = properties;
        this.users       = users;
        this.cloud       = cloud;
        this.clusterName = clusterName;
    }

    /**
     * @return the check that Gitea's database can be reached from inside the cluster of the platform, to depend on
     */
    public ITerraformDependable databaseReachable(@NonNull CloudProvider platform) {
        return platform.databaseReachable(properties.getValue(GITEA_DB_HOST), DB_PORT, images);
    }

    /**
     * Installs the Gitea chart against the cluster targeted by {@code helmProvider}.
     *
     * @param scope        the CDK stack the release is scoped to.
     * @param helmProvider the Helm provider wired to the target cluster (Azure aliases its provider).
     * @param dependsOn    must include the cluster's dependables (so the API server is reachable), and the claim if any.
     * @param claim        the claim on the volume of the repositories, or empty for the chart to create its own
     */
    public Release deploy(@NonNull Construct scope,
                          @NonNull HelmProvider helmProvider,
                          @NonNull List<? extends ITerraformDependable> dependsOn,
                          @NonNull Optional<String> claim) {
        Secret secret = Secret.Builder
            .create(scope, "giteaSecrets")
            .metadata(SecretMetadata.builder()
                                    .name(SECRET_NAME)
                                    .namespace("default")
                                    .build())
            .data(secretData())
            .dependsOn(dependsOn)
            .build();

        List<ITerraformDependable> releaseDependsOn = new ArrayList<>(dependsOn);
        releaseDependsOn.add(secret);

        return Release.Builder.create(scope, "gitea")
                              .provider(helmProvider)
                              .name("gitea")
                              .chart(CdkUtils.vendoredChart(scope, "giteaChart", CHART_FILE))
                              .namespace("default")
                              .atomic(true)
                              .timeout(600)
                              .values(List.of(values(claim)))
                              .dependsOn(releaseDependsOn)
                              .build();
    }

    /**
     * The Postgres database Gitea keeps its metadata in, one per cluster of a cloud, as Postgres identifiers allow, eg
     * {@code gitea_gcp_full_emrys_cluster}.  It has the cloud in its name as the cluster name has none, so that the clusters of the same
     * env on different clouds, which share the Postgres, do not share the repositories' records, each having its own volume with the files.
     */
    String databaseName() {
        return "gitea_" + cloud.toString().toLowerCase(Locale.ROOT) + "_" + clusterName.replaceAll("[^A-Za-z0-9_]", "_");
    }

    /**
     * One of disable, require, verify-ca or verify-full, which Gitea and psql both take.
     */
    private String sslMode() {
        String sslMode = properties.getValue(GITEA_DB_SSL_MODE, "");
        return sslMode.isBlank() ? "require" : sslMode;
    }

    /**
     * The size of the volume holding the git repositories.
     */
    public String storageSize() {
        String size = properties.getValue(GITEA_STORAGE_SIZE, "");
        return size.isBlank() ? "10Gi" : size;
    }

    /**
     * Where, in the cloud's bucket, Gitea's blobs go.
     */
    String basePath() {
        return "gitea/" + clusterName + "/";
    }

    Map<String, String> secretData() {
        Map<String, String> data = new LinkedHashMap<>();
        data.put(ADMIN_USERNAME_KEY, properties.getValue(GITEA_ADMIN_USERNAME));
        data.put(ADMIN_PASSWORD_KEY, checkedPassword(properties.getValue(GITEA_ADMIN_PASSWORD),
                                                    "the Gitea admin " + properties.getValue(GITEA_ADMIN_USERNAME)
                                                    + " (GITEA_ADMIN_PASSWORD)"));
        data.put(DATABASE_SECTION_KEY, iniSection(databaseSection()));
        data.put(STORAGE_SECTION_KEY, iniSection(storageSection()));
        data.put(DB_PASSWORD_KEY, properties.getValue(GITEA_DB_PASSWORD));
        Optional<GiteaSignIn> signIn = signIn();
        data.put(USERS_KEY, GiteaAccess.of(properties) == GiteaAccess.PASSWORD ? usersList() : "");
        signIn.ifPresent(s -> {
            data.put(OAUTH_ID_KEY, s.clientId());
            data.put(OAUTH_SECRET_KEY, s.clientSecret());
        });
        return data;
    }

    private Optional<GiteaSignIn> signIn() {
        if (GiteaAccess.of(properties) != GiteaAccess.OIDC) {
            return Optional.empty();
        }
        return GiteaSignIn.of(properties, properties.getOidcIssuerUrl(cloud),
                              properties.getCloudValue(cloud, AfonCloudProperty.JUPYTER_DOMAIN_NAME));
    }

    /**
     * What the chart's values have of {@link GiteaAccess#TOKEN}: no registration and no password form, as members never sign in to Gitea, and a repository
     * made by the first push to it, as they have no web interface to make one in.  Basic authentication stays, as it is how the hub, with the admin's
     * password, makes a member's token, which a member, whose password no one knows, cannot.
     */
    private static void addTokenAccess(Map<String, Object> config) {
        config.put("service", Map.of("ENABLE_PASSWORD_SIGNIN_FORM", false,
                                     "DISABLE_REGISTRATION", true));
        config.put("repository", Map.of("ENABLE_PUSH_CREATE_USER", true));
    }

    /**
     * What the chart's values have of the sign-in of a project stack: the authentication source, which only a member passes, and the settings that
     * leave no way in by password.
     */
    private static void addSignIn(GiteaSignIn signIn, Map<String, Object> gitea, Map<String, Object> config) {
        gitea.put("oauth", List.of(Map.of(
            "name", AUTH_NAME,
            "provider", "openidConnect",
            "existingSecret", SECRET_NAME,
            "autoDiscoverUrl", signIn.issuer() + "/.well-known/openid-configuration",
            "scopes", "openid email profile",
            "requiredClaimName", signIn.member().claim(),
            "requiredClaimValue", signIn.member().value())));
        config.put("server", Map.of("LFS_START_SERVER", true,
                                    "DOMAIN", signIn.domain(),
                                    "ROOT_URL", "https://" + signIn.domain() + "/"));
        config.put("service", Map.of("ENABLE_PASSWORD_SIGNIN_FORM", false,
                                     "ENABLE_BASIC_AUTHENTICATION", false,
                                     "DISABLE_REGISTRATION", true));
        config.put("openid", Map.of("ENABLE_OPENID_SIGNIN", false,
                                    "ENABLE_OPENID_SIGNUP", false));
        // linking is off, so that a sign-in is never given an account that has its name, eg one of users.csv, or of another member
        config.put("oauth2_client", Map.of("ENABLE_AUTO_REGISTRATION", true,
                                           "REGISTER_EMAIL_CONFIRM", false,
                                           "USERNAME", "email",
                                           "ACCOUNT_LINKING", "disabled"));
    }

    /**
     * The users, other than the admin, which the chart manages, one {@code username,email,password} per line: the
     * password last, so that the shell reading it takes the rest of the line, whatever it holds.
     */
    String usersList() {
        String admin = properties.getValue(GITEA_ADMIN_USERNAME);
        return users.getAdmins()
                    .stream()
                    .filter(user -> !user.username().equals(admin))
                    .map(user -> user.username() + "," + email(user) + ","
                                 + checkedPassword(user.password(), "user " + user.username() + " of users.csv") + "\n")
                    .collect(Collectors.joining());
    }

    /**
     * @param password the password, which is never in the message
     * @param owner    whose it is, for the message
     * @throws IllegalArgumentException if it is shorter than {@link #MIN_PASSWORD_LENGTH}
     */
    private static String checkedPassword(String password, String owner) {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException(String.format(
                "The password of %s is not set or shorter than %d characters, which Gitea requires", owner, MIN_PASSWORD_LENGTH));
        }
        return password;
    }

    private static String email(AfonUser user) {
        String email = user.email();
        return email == null || email.isBlank() ? user.username() + "@" + NO_EMAIL_DOMAIN : email;
    }

    Map<String, String> databaseSection() {
        Map<String, String> section = new LinkedHashMap<>();
        section.put("DB_TYPE", "postgres");
        section.put("HOST", properties.getValue(GITEA_DB_HOST) + ":" + DB_PORT);
        section.put("NAME", databaseName());
        section.put("USER", properties.getValue(GITEA_DB_USERNAME));
        section.put("PASSWD", properties.getValue(GITEA_DB_PASSWORD));
        section.put("SSL_MODE", sslMode());
        return section;
    }

    /**
     * Gitea's default {@code [storage]}, which every kind of blob it stores in object storage inherits.  S3 and GCS
     * are both reached through Gitea's S3 client ({@code minio}), GCS by its S3 compatible API.
     */
    Map<String, String> storageSection() {
        String              bucket  = properties.getCloudValue(cloud, AfonCloudProperty.GITEA_BUCKET);
        if (bucket.isBlank()) {
            throw new IllegalArgumentException(cloud.toString().toUpperCase(Locale.ROOT)
                                               + "_GITEA_BUCKET is not set, which Gitea needs for its storage, so create it with "
                                               + cloud + "-create and set it");
        }
        Map<String, String> section = new LinkedHashMap<>();
        switch (cloud) {
            case AWS -> {
                String region = properties.getValue(AWS_REGION);
                section.put("STORAGE_TYPE", "minio");
                section.put("MINIO_ENDPOINT", "s3." + region + ".amazonaws.com");
                section.put("MINIO_LOCATION", region);
                section.put("MINIO_BUCKET", bucket);
                section.put("MINIO_BASE_PATH", basePath());
                section.put("MINIO_USE_SSL", "true");
                section.put("MINIO_ACCESS_KEY_ID", properties.getValue(AWS_ACCESS_KEY_ID));
                section.put("MINIO_SECRET_ACCESS_KEY", properties.getValue(AWS_SECRET_ACCESS_KEY));
            }
            case GCP -> { // GCP accepts S3 requests, apparently...
                section.put("STORAGE_TYPE", "minio");
                section.put("MINIO_ENDPOINT", "storage.googleapis.com");
                section.put("MINIO_LOCATION", properties.getValue(GCP_REGION));
                section.put("MINIO_BUCKET", bucket);
                section.put("MINIO_BASE_PATH", basePath());
                section.put("MINIO_USE_SSL", "true");
                section.put("MINIO_ACCESS_KEY_ID", properties.getValue(GCP_HMAC_ACCESS_ID));
                section.put("MINIO_SECRET_ACCESS_KEY", properties.getValue(GCP_HMAC_SECRET));
            }
            case AZURE -> {
                Map<String, String> connection = parseConnectionString(properties.getValue(AZURE_CONNECTION_STRING));
                String              account    = required(connection, "AccountName");
                String              suffix     = connection.getOrDefault("EndpointSuffix", "core.windows.net");
                section.put("STORAGE_TYPE", "azureblob");
                section.put("AZURE_BLOB_ENDPOINT", "https://" + account + ".blob." + suffix);
                section.put("AZURE_BLOB_ACCOUNT_NAME", account);
                section.put("AZURE_BLOB_ACCOUNT_KEY", required(connection, "AccountKey"));
                section.put("AZURE_BLOB_CONTAINER", bucket);
                section.put("AZURE_BLOB_BASE_PATH", basePath());
            }
        }
        return section;
    }

    /**
     * Values for the {@code gitea} chart.  The secret settings are not here, but in {@link #SECRET_NAME}, which the
     * chart merges into app.ini, picking only the app.ini sections out of it.
     */
    String values(Optional<String> claim) {
        Map<String, Object> createDatabase = Map.of(
            "name", "create-database",
            "image", images.postgresAlpine(),
            "command", List.of("sh", "-c", """
                set -e
                until pg_isready -h "$PGHOST" -p "$PGPORT" -U "$PGUSER"; do echo 'waiting for postgres'; sleep 2; done
                psql -d postgres -tAc "SELECT 1 FROM pg_database WHERE datname='$GITEA_DB'" | grep -q 1 \\
                  || psql -d postgres -c "CREATE DATABASE \\"$GITEA_DB\\""
                """),
            "env", List.of(
                Map.of("name", "PGHOST", "value", properties.getValue(GITEA_DB_HOST)),
                Map.of("name", "PGPORT", "value", String.valueOf(DB_PORT)),
                Map.of("name", "PGUSER", "value", properties.getValue(GITEA_DB_USERNAME)),
                Map.of("name", "PGPASSWORD", "valueFrom",
                       Map.of("secretKeyRef", Map.of("name", SECRET_NAME, "key", DB_PASSWORD_KEY))),
                Map.of("name", "PGSSLMODE", "value", sslMode()),
                Map.of("name", "GITEA_DB", "value", databaseName())));

        // Runs with the chart's configure-gitea, as it does, against the app.ini it leaves on the volume.
        Map<String, Object> createUsers = Map.of(
            "name", "create-users",
            "image", images.gitea(),
            "command", List.of("bash", "-c", """
                set -euo pipefail
                # The table's rows start with the user's id, unlike any log lines above it.
                existing=$(gitea admin user list 2>/dev/null | awk '$1 ~ /^[0-9]+$/ {print $2}')
                while IFS=, read -r username email password; do
                  [ -n "$username" ] || continue
                  if grep -qxF -- "$username" <<< "$existing"; then
                    echo "Setting the password of $username"
                    gitea admin user change-password --username "$username" --password "$password" --must-change-password=false
                  else
                    echo "Creating $username"
                    gitea admin user create --username "$username" --email "$email" --password "$password" --must-change-password=false
                  fi
                done <<< "$GITEA_USERS"
                """),
            "env", List.of(
                Map.of("name", "GITEA_APP_INI", "value", "/data/gitea/conf/app.ini"),
                Map.of("name", "GITEA_CUSTOM", "value", "/data/gitea"),
                Map.of("name", "GITEA_WORK_DIR", "value", "/data"),
                Map.of("name", "GITEA_TEMP", "value", "/tmp/gitea"),
                Map.of("name", "HOME", "value", "/data/gitea/git"),
                Map.of("name", "GITEA_USERS", "valueFrom",
                       Map.of("secretKeyRef", Map.of("name", SECRET_NAME, "key", USERS_KEY)))),
            "volumeMounts", List.of(Map.of("name", "temp", "mountPath", "/tmp"),
                                    Map.of("name", "data", "mountPath", "/data")));

        Map<String, Object> persistence = claim
            .<Map<String, Object>>map(name -> Map.of("create", false, "claimName", name))
            .orElseGet(() -> {
                // The chart's default resource-policy "keep" would leave the PVC, and so its cloud disk, behind on
                // uninstall, outliving the cluster; a null value removes the key from the chart's defaults.
                Map<String, Object> noResourcePolicy = new HashMap<>();
                noResourcePolicy.put("helm.sh/resource-policy", null);
                return Map.of("size", storageSize(), "annotations", noResourcePolicy);
            });

        Map<String, Object> config = new HashMap<>();
        config.put("server", Map.of("LFS_START_SERVER", true));
        Map<String, Object> gitea = new HashMap<>();
        // The pod reads the secret only when it starts, so it is restarted whenever the secret changes, eg
        // users.csv.  A digest of all of it, whose other secrets keep the users' passwords from being guessed.
        gitea.put("podAnnotations", Map.of("checksum/" + SECRET_NAME, sha256Hex(secretData().toString())));
        gitea.put("admin", Map.of("existingSecret", SECRET_NAME));
        gitea.put("config", config);
        gitea.put("additionalConfigSources", List.of(Map.of("secret", Map.of(
            "secretName", SECRET_NAME,
            "items", List.of(Map.of("key", DATABASE_SECTION_KEY, "path", DATABASE_SECTION_KEY),
                             Map.of("key", STORAGE_SECTION_KEY, "path", STORAGE_SECTION_KEY))))));
        signIn().ifPresent(signIn -> addSignIn(signIn, gitea, config));
        if (GiteaAccess.of(properties) == GiteaAccess.TOKEN) {
            addTokenAccess(config);
        }

        Map<String, Object> values = Map.of(
            // The repositories' volume: the claimed one, else one of the cluster's default StorageClass.
            "persistence", persistence,
            // The image of the whole pod, not only of create-users: the chart's own main and init containers would otherwise keep
            // the chart's registry, repository and appVersion, and so not be pulled from the registry where the image is signed.
            "image", Map.of("fullOverride", images.gitea()),
            // A single replica on a ReadWriteOnce volume: the old pod must let go of it before the new one starts.
            "strategy", Map.of("type", "Recreate"),
            "preExtraInitContainers", List.of(createDatabase),
            "postExtraInitContainers", List.of(createUsers),
            "gitea", gitea,
            "postgresql", Map.of("enabled", false),
            "postgresql-ha", Map.of("enabled", false),
            "valkey", Map.of("enabled", false),
            "valkey-cluster", Map.of("enabled", false));

        // JSON is valid YAML; canonical so that Helm, diffing the values as text, sees no spurious change.
        return CdkUtils.toCanonicalJson(values);
    }

    private static String sha256Hex(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                                                         .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * An app.ini section as the chart's additional config sources take it: one {@code KEY=value} per line.
     */
    static String iniSection(Map<String, String> settings) {
        StringBuilder ini = new StringBuilder();
        settings.forEach((key, value) -> ini.append(key).append('=').append(value).append('\n'));
        return ini.toString();
    }

    /**
     * Azure's {@code Key=Value;...} storage connection string; values, eg base64 keys, may themselves hold '='.
     */
    static Map<String, String> parseConnectionString(String connectionString) {
        Map<String, String> parts = new LinkedHashMap<>();
        for (String part : connectionString.split(";")) {
            String[] keyValue = part.split("=", 2);
            if (keyValue.length == 2) {
                parts.put(keyValue[0].trim(), keyValue[1].trim());
            }
        }
        return parts;
    }

    private static String required(Map<String, String> connection, String key) {
        String value = connection.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(AZURE_CONNECTION_STRING + " has no " + key);
        }
        return value;
    }
}
