package health.emrys.afon.cdk.configs;

import health.emrys.afon.cdk.CdkUtils;
import health.emrys.afon.cdk.CloudProvider;
import health.emrys.afon.cdk.azure.AzureWorkloadIdentity;
import health.emrys.afon.cdk.DockerImageResolver;
import io.cdktn.cdktn.ITerraformDependable;
import io.cdktn.providers.kubernetes.deployment.*;
import io.cdktn.providers.kubernetes.job_v1.JobV1;
import io.cdktn.providers.kubernetes.job_v1.JobV1Metadata;
import io.cdktn.providers.kubernetes.job_v1.JobV1Spec;
import io.cdktn.providers.kubernetes.job_v1.JobV1Timeouts;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplate;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateMetadata;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateSpec;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateSpecContainer;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateSpecContainerEnv;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateSpecContainerVolumeMount;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateSpecInitContainer;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateSpecInitContainerEnv;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateSpecInitContainerVolumeMount;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateSpecVolume;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateSpecVolumeEmptyDir;
import io.cdktn.providers.kubernetes.secret.Secret;
import io.cdktn.providers.kubernetes.secret.SecretMetadata;
import io.cdktn.providers.kubernetes.service.Service;
import io.cdktn.providers.kubernetes.service.ServiceSpecPort;
import io.cdktn.providers.kubernetes.service_account.ServiceAccount;
import io.cdktn.providers.kubernetes.service_account.ServiceAccountMetadata;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.polaris.keycloak.KeyCloakHelper;
import health.emrys.afon.security.keycloak.KeyCloakConfigurer;
import org.jspecify.annotations.NonNull;
import software.constructs.Construct;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static health.emrys.afon.cdk.CdkHelper.clusterIpService;
import static health.emrys.afon.cdk.CdkHelper.initJobEnvFromSecret;
import static health.emrys.afon.cdk.CdkHelper.jobEnvFromSecret;
import static health.emrys.afon.config.AfonProperty.*;
import static health.emrys.afon.polaris.PolarisConstants.*;
import static java.lang.String.format;

public class PolarisConfig extends Construct {

    private static final String DB_INIT_JOB          = "polaris-db-init";
    /** The version of the database schema that Polaris expects, which its {@code schema.sql} inserts. */
    private static final int    DB_SCHEMA_VERSION    = 6;
    private static final String REALM                = "POLARIS";
    private static final String SECRETS_DIR          = "/etc/app-secrets";
    private static final String SECRET_NAME          = "polaris-secret";
    private static final String DB_PASSWORD_KEY      = "db-password";
    private static final String PRINCIPAL_SECRET_KEY = "polaris-secret";
    private static final String SECRET_VOLUME        = "secret-volume";
    private static final String POLARIS_ENV_FILE     = "polaris_env.sh";
    private static final String GCP_CREDENTIALS_FILE = "service-account.json";
    /**
     * Quarkus' management interface, which serves Polaris' health checks (not the API port).
     */
    // TODO make DB_PORT configurable via properties?
    public static final  int    DB_PORT              = 5432;
    public static final  int    MANAGEMENT_PORT      = 8182;
    public static final  String MANAGEMENT_PORT_NAME = "management";
    public static final  String HEALTH_READY_PATH    = "/q/health/ready";

    private final JobV1               polarisDbInitJob;
    private final ServiceSpecPort     polarisSpecPort;
    private final ServiceSpecPort     polarisManagementSpecPort;
    private final Map<String, String> polarisLabels;
    private final CloudProvider       cloudProvider;
    private final DockerImageResolver images;
    /**
     * The client ID of the app, if the Polaris pod authenticates by AKS workload identity, else null
     */
    private final String              workloadIdentityClientId;

    public static final void main(String[] args) throws Exception {
        System.out.println(createDbScript("/tmp/for_testing_only.txt"));
    }

    public PolarisConfig(@NonNull Construct scope,
                         @NonNull String id,
                         CloudProvider cloudProvider,
                         AfonPropertyProvider properties,
                         DockerImageResolver images
    ) {
        super(scope, id);
        this.images                   = images;
        this.cloudProvider            = cloudProvider;
        this.workloadIdentityClientId = AfonCloud.AZURE.toString().equalsIgnoreCase(cloudProvider.getId())
                                        && AzureWorkloadIdentity.isEnabled(properties)
                                        ? properties.getValue(AZURE_APP_ID)
                                        : null;
        // Configure the Kubernetes Provider
        cloudProvider.configureK8s();

        // Define a Kubernetes Secret
        // The data must be Base64 encoded. Each key in the secret will become a file in the volume mount.
        Map<String, String> secretData = new HashMap<>();
        secretData.put(POLARIS_ENV_FILE, getProviderCredentials(properties, cloudProvider.getId()));
        String gcpCredentials = gcpCredentials(properties, cloudProvider.getId());
        if (!gcpCredentials.isBlank()) {
            secretData.put(GCP_CREDENTIALS_FILE, gcpCredentials);
        }
        // the DB password and the root principal's secret, for the env of the db init job, which is not plain values,
        // as tofu would print those in clear
        secretData.put(DB_PASSWORD_KEY, properties.getValue(POLARIS_DB_PASSWORD));
        secretData.put(PRINCIPAL_SECRET_KEY, properties.getValue(POLARIS_SECRET));
        Secret polarisSecretResource = Secret.Builder
            .create(this, "polarisSecret")
            .dependsOn(cloudProvider.getDependables())
            .metadata(SecretMetadata.builder().name(SECRET_NAME).build())
            .data(secretData)
            .type("Opaque")
            .build();

        // Shared db instance needs a per-domain database plus the Polaris schema and
        // root principal in it.
        // polaris-db-init job creates/bootstraps these if absent before Polaris starts.
        polarisDbInitJob = buildDbInitJob(
            this,
            withSecret(databaseDependencies(cloudProvider, properties), polarisSecretResource),
            properties.getValue(POLARIS_DB_HOST),
            polarisDbName(properties, cloudProvider.getId()),
            properties.getValue(POLARIS_ID),
            properties.getValue(POLARIS_DB_USERNAME),
            properties.hasProperty(POLARIS_DB_BOOTSTRAP) && "true".equalsIgnoreCase(properties.getValue(POLARIS_DB_BOOTSTRAP, "").trim()),
            images);

        polarisSpecPort           = ServiceSpecPort.builder()
                                                   .name("web")
                                                   .port(8181)
                                                   .targetPort("8181")
                                                   .protocol("TCP")
                                                   .build();
        polarisManagementSpecPort = ServiceSpecPort.builder()
                                                   .name(MANAGEMENT_PORT_NAME)
                                                   .port(MANAGEMENT_PORT)
                                                   .targetPort(String.valueOf(MANAGEMENT_PORT))
                                                   .protocol("TCP")
                                                   .build();

        polarisLabels = Map.of("app", "polaris");
    }

    public ServiceSpecPort getPolarisSpecPort() {
        return polarisSpecPort;
    }

    public ServiceSpecPort getPolarisManagementSpecPort() {
        return polarisManagementSpecPort;
    }

    public Map<String, String> getPolarisLabels() {
        return polarisLabels;
    }

    /** The table, in the database of Polaris, that says which {@code POLARIS_ID} the database is bootstrapped for: Polaris itself keeps the client id of {@code root} hashed. */
    static final String BOOTSTRAP_MARKER_TABLE = "public.afon_polaris_bootstrap";

    /**
     * The script of the init container of the db-init Job, which makes the database if it is absent and touches {@code bootstrapFlag} if it needs no bootstrap, see
     * {@link AfonProperty#POLARIS_DB_BOOTSTRAP} for when it makes the database again.  It reads {@code PGHOST}, {@code PGPORT}, {@code PGUSER}, {@code POLARIS_DB},
     * {@code POLARIS_ID} and {@code BOOTSTRAP} from its env.
     * <p>
     * The database that is about to be bootstrapped is marked with the {@code POLARIS_ID} it is bootstrapped for, in {@value #BOOTSTRAP_MARKER_TABLE}.  A database that is
     * bootstrapped, and has another marker or none (one that an earlier deploy made), is made again only under the flag; with the marker that it has, a deploy that follows,
     * with the flag still on, makes nothing again.
     * <p>
     * The database that is about to be bootstrapped is given its schema, which Polaris's admin tool does not make.  One that is bootstrapped, and kept, has its tables
     * migrated to {@value #DB_SCHEMA_VERSION}, the version that Polaris expects: Polaris has no migrations of its own, and refuses every request until they are made.
     * Each migration is of one version to the next, in a transaction that records the new version, so it is made once.  They are those of the upgrade notes of Polaris
     * 1.7.0 and 1.8.0: when {@code polaris.version} changes, check whether the version that its {@code schema.sql} inserts has, and add the migration if so.
     * <p>
     * The SQL has no dollar quoting, as Kubernetes makes {@code $$} of a command a single dollar.
     */
    static String createDbScript(String bootstrapFlag) {
        String marker = "SELECT polaris_id FROM " + BOOTSTRAP_MARKER_TABLE + " LIMIT 1";
        return String.join(
            "\n",
            "set -e",
            "until pg_isready -h \"$PGHOST\" -p \"$PGPORT\" -U \"$PGUSER\"; do echo 'waiting for postgres'; sleep 2; done",
            "psql -d postgres -tAc \"SELECT 1 FROM pg_database WHERE datname='$POLARIS_DB'\" | grep -q 1 \\",
            "  || psql -d postgres -c \"CREATE DATABASE \\\"$POLARIS_DB\\\"\"",
            // Polaris's relational-jdbc schema lives in its own "polaris_schema" schema, not "public".
            "if [ \"$(psql -d \"$POLARIS_DB\" -tAc \"SELECT to_regclass('polaris_schema.entities')\")\" = 'polaris_schema.entities' ]; then",
            // bootstrap runs once, and sets the client id of root: a database bootstrapped for another POLARIS_ID has not the one of this deploy.  With the flag it is dropped
            // (even if connected, as the Polaris of an earlier deploy is) and made again, to be bootstrapped; otherwise it is left, and flagged as bootstrapped
            "  if [ \"$BOOTSTRAP\" = true ] && [ \"$(psql -d \"$POLARIS_DB\" -tAc \"" + marker + "\" 2>/dev/null || true)\" != \"$POLARIS_ID\" ]; then",
            "    echo \"polaris db $POLARIS_DB is not bootstrapped for $POLARIS_ID: dropping it and making it again\"",
            "    psql -d postgres -c \"DROP DATABASE \\\"$POLARIS_DB\\\" WITH (FORCE)\"",
            "    psql -d postgres -c \"CREATE DATABASE \\\"$POLARIS_DB\\\"\"",
            "  else",
            // the database is kept, so its tables are brought to the version that Polaris expects
            "    schema_version() { psql -d \"$POLARIS_DB\" -tAc \"SELECT version_value FROM polaris_schema.version WHERE version_key = 'version'\"; }",
            "    migrate() { echo \"migrating the polaris schema to version $1\"; psql -d \"$POLARIS_DB\" -v ON_ERROR_STOP=1 -1 -c \"$2\" \\",
            "      -c \"UPDATE polaris_schema.version SET version_value = $1 WHERE version_key = 'version'\"; }",
            "    if [ \"$(schema_version)\" = 4 ]; then",
            "      migrate 5 \"ALTER TABLE polaris_schema.events ALTER COLUMN catalog_id DROP NOT NULL;",
            "        UPDATE polaris_schema.events SET catalog_id = NULL WHERE catalog_id = '__realm__'\"",
            "    fi",
            "    if [ \"$(schema_version)\" = 5 ]; then",
            "      migrate 6 \"DROP INDEX IF EXISTS polaris_schema.idx_locations;",
            "        CREATE INDEX idx_locations ON polaris_schema.entities USING btree (realm_id, catalog_id, location_without_scheme)",
            "        WHERE location_without_scheme IS NOT NULL\"",
            "    fi",
            "    if [ \"$(schema_version)\" != " + DB_SCHEMA_VERSION + " ]; then",
            "      echo \"Failed: the polaris schema is version $(schema_version), which has no migration to " + DB_SCHEMA_VERSION + "\" >&2",
            "      exit 1",
            "    fi",
            "    touch " + bootstrapFlag,
            "  fi",
            "fi",
            // the bootstrap that follows makes the tables, but not their schema, and sets the client id of root to what the marker says
            "if [ ! -f " + bootstrapFlag + " ]; then",
            "  psql -d \"$POLARIS_DB\" -c 'CREATE SCHEMA IF NOT EXISTS polaris_schema'",
            "  psql -d \"$POLARIS_DB\" -c \"CREATE TABLE IF NOT EXISTS " + BOOTSTRAP_MARKER_TABLE + " (polaris_id text NOT NULL)\"",
            "  psql -d \"$POLARIS_DB\" -c \"DELETE FROM " + BOOTSTRAP_MARKER_TABLE + "\"",
            "  psql -d \"$POLARIS_DB\" -c \"INSERT INTO " + BOOTSTRAP_MARKER_TABLE + " VALUES ('$POLARIS_ID')\"",
            "fi",
            "echo 'polaris db ready'");
    }

    /**
     * One-shot Job that prepares the Polaris database on the shared Postgres instance:
     * <ol>
     *   <li>an initContainer creates the database and its schema (if absent), or migrates the tables
     *       that are there to the version that Polaris expects, see {@link #createDbScript};</li>
     *   <li>the main container runs {@code apache/polaris-admin-tool}'s {@code bootstrap} command —
     *       the same tool Polaris itself ships for this — to create the tables and the root
     *       principal ({@code POLARIS_ID}/{@code POLARIS_SECRET}) for the {@value REALM} realm,
     *       skipping if the initContainer found it already done.
     * </ol>
     * The skip check matters because {@code bootstrap} is not idempotent: rerunning it against an
     * already-bootstrapped realm fails (it demands a {@code purge} first), which would otherwise
     * break every redeploy after the first. Unlike {@link GuacamoleConfig}'s db-init Job, the schema
     * SQL itself isn't hand-rolled here — it comes from Polaris's own admin tool, so it stays in
     * lock-step with whatever schema version the deployed Polaris image actually expects.
     */
    private static JobV1 buildDbInitJob(Construct scope,
                                        List<ITerraformDependable> dependsOn,
                                        String host,
                                        String dbName,
                                        String polarisId,
                                        String dbUser,
                                        boolean bootstrapAgain,
                                        DockerImageResolver images
    ) {
        String stateDir      = "/state";
        String bootstrapFlag = stateDir + "/already-bootstrapped";

        String createDbScript = createDbScript(bootstrapFlag);

        JobV1SpecTemplateSpecInitContainer dbCreate = JobV1SpecTemplateSpecInitContainer
            .builder()
            .name("db-create")
            .image(images.postgresAlpine())
            .command(List.of("sh", "-c", createDbScript))
            .env(List.of(
                initJobEnv("PGHOST", host),
                initJobEnv("PGPORT", String.valueOf(DB_PORT)),
                initJobEnv("PGUSER", dbUser),
                initJobEnvFromSecret("PGPASSWORD", SECRET_NAME, DB_PASSWORD_KEY),
                initJobEnv("POLARIS_DB", dbName),
                initJobEnv("POLARIS_ID", polarisId),
                initJobEnv("BOOTSTRAP", String.valueOf(bootstrapAgain))))
            .volumeMount(List.of(JobV1SpecTemplateSpecInitContainerVolumeMount.builder()
                                                                              .name("state")
                                                                              .mountPath(stateDir)
                                                                              .build()))
            .build();

        // apache/polaris-admin-tool's entrypoint runs the bootstrap tool directly (no shell), so
        // "sh -c" is used here to make the skip conditional on the initContainer's flag file.
        String bootstrapScript = String.join(
            "\n",
            "set -e",
            "if [ -f " + bootstrapFlag + " ]; then",
            "  echo 'Polaris realm " + REALM + " already bootstrapped, skipping'",
            "  exit 0",
            "fi",
            "java -jar /deployments/polaris-admin-tool.jar bootstrap -r " + REALM
            + " -c \"" + REALM + ",$POLARIS_ID,$POLARIS_SECRET\"");

        JobV1SpecTemplateSpecContainer bootstrap = JobV1SpecTemplateSpecContainer
            .builder()
            .name("bootstrap")
            .image(images.polarisAdminTool())
            .command(List.of("sh", "-c", bootstrapScript))
            .env(List.of(
                jobEnv("POLARIS_PERSISTENCE_TYPE", "relational-jdbc"),
                jobEnv(
                    "QUARKUS_DATASOURCE_JDBC_URL",
                    format("jdbc:postgresql://%s:%d/%s", host, DB_PORT, dbName)),
                jobEnv("QUARKUS_DATASOURCE_USERNAME", dbUser),
                jobEnvFromSecret("QUARKUS_DATASOURCE_PASSWORD", SECRET_NAME, DB_PASSWORD_KEY),
                jobEnv("POLARIS_ID", polarisId),
                jobEnvFromSecret("POLARIS_SECRET", SECRET_NAME, PRINCIPAL_SECRET_KEY)))
            .volumeMount(List.of(JobV1SpecTemplateSpecContainerVolumeMount.builder()
                                                                          .name("state")
                                                                          .mountPath(stateDir)
                                                                          .readOnly(true)
                                                                          .build()))
            .build();

        return JobV1.Builder.create(scope, "polarisDbInitJob")
                            .dependsOn(dependsOn)
                            // The provider waits only 1 minute for completion by default, most of which is spent
                            // pulling the images before any work runs. The work itself takes a few seconds.
                            .timeouts(JobV1Timeouts.builder().create("10m").build())
                            .metadata(JobV1Metadata.builder().name(DB_INIT_JOB).namespace("default").build())
                            .spec(JobV1Spec.builder()
                                           .backoffLimit(6)
                                           .template(JobV1SpecTemplate.builder()
                                                                      .metadata(JobV1SpecTemplateMetadata.builder()
                                                                                                         .labels(Map.of("app", DB_INIT_JOB))
                                                                                                         .build())
                                                                      .spec(JobV1SpecTemplateSpec.builder()
                                                                                                 .restartPolicy("OnFailure")
                                                                                                 .initContainer(List.of(dbCreate))
                                                                                                 .container(List.of(bootstrap))
                                                                                                 .volume(List.of(JobV1SpecTemplateSpecVolume.builder()
                                                                                                                                            .name("state")
                                                                                                                                            .emptyDir(JobV1SpecTemplateSpecVolumeEmptyDir.builder().build())
                                                                                                                                            .build()))
                                                                                                 .build())
                                                                      .build())
                                           .build())
                            .build();
    }

    private List<ITerraformDependable> databaseDependencies(CloudProvider cloudProvider, AfonPropertyProvider properties) {
        List<ITerraformDependable> dependencies = new ArrayList<>(cloudProvider.getDependables());
        dependencies.add(cloudProvider.databaseReachable(properties.getValue(POLARIS_DB_HOST), DB_PORT, images));
        return dependencies;
    }

    private static List<ITerraformDependable> withSecret(List<? extends ITerraformDependable> dependsOn, Secret secret) {
        List<ITerraformDependable> all = new ArrayList<>(dependsOn);
        all.add(secret);
        return all;
    }

    private static JobV1SpecTemplateSpecContainerEnv jobEnv(String name, String value) {
        return JobV1SpecTemplateSpecContainerEnv.builder().name(name).value(value).build();
    }

    private static JobV1SpecTemplateSpecInitContainerEnv initJobEnv(String name, String value) {
        return JobV1SpecTemplateSpecInitContainerEnv.builder().name(name).value(value).build();
    }

    /**
     * Returns the Polaris env exports for the given deployment.
     * Only the credentials of the deployment cloud are required: those of the other clouds
     * are exported only if present, eg to vend credentials to catalogs across clouds,
     * so that a single-cloud deployment does not depend on the properties of other clouds.
     */
    static String getProviderCredentials(
        AfonPropertyProvider properties,
        String deploymentId
    ) {
        AfonCloud           deploymentCloud  = toCloud(deploymentId);
        Map<String, String> env              = new TreeMap<>();
        boolean             workloadIdentity = deploymentCloud == AfonCloud.AZURE && AzureWorkloadIdentity.isEnabled(properties);
        if (deploymentCloud == AfonCloud.AZURE) {
            AzureWorkloadIdentity.validate(properties);
        }
        getPolarisProperties(deploymentCloud)
            .forEach((property, envName) -> {
                // A workload identity has no secret, and a blank AZURE_CLIENT_SECRET would stop the Azure SDK from using its token
                if (!(workloadIdentity && property == AZURE_APP_SECRET)) {
                    env.put(envName, properties.getValue(property));
                }
            });
        Arrays.stream(AfonCloud.values())
              .filter(cloud -> cloud != deploymentCloud)
              .forEach(cloud -> getPolarisCredentialProperties(cloud).forEach((property, envName) -> {
                  String value = properties.getValue(property, "");
                  if (!value.isBlank()) {
                      env.put(envName, value);
                  }
              }));
        List<String> exports = env
            .entrySet()
            .stream()
            .map(e -> format("export %s='%s'", e.getKey(), e.getValue()))
            .toList();
        String gcpExport = gcpCredentials(properties, deploymentId).isBlank()
                           ? ""
                           : format("export %s='%s'", GOOGLE_APPLICATION_CREDENTIALS.getName(), SECRETS_DIR + "/" + GCP_CREDENTIALS_FILE);

        String kcConfig = kcExports(properties, deploymentCloud);

        String pgConfig = format(
            """
            export POLARIS_PERSISTENCE_TYPE="relational-jdbc"
            export QUARKUS_DATASOURCE_JDBC_URL="jdbc:postgresql://%s:%d/%s"
            export QUARKUS_DATASOURCE_USERNAME=postgres
            export QUARKUS_DATASOURCE_PASSWORD="%s"
            
            """,
            properties.getValue(POLARIS_DB_HOST),
            DB_PORT,
            polarisDbName(properties, deploymentId),
            properties.getValue(POLARIS_DB_PASSWORD));

        return pgConfig + format(
            """
            %s
            
            %s
            %s
            
            export QUARKUS_LOG_CATEGORY__ORG_APACHE_POLARIS_SERVICE_CATALOG_API__LEVEL=DEBUG
            export QUARKUS_LOG_CATEGORY__ORG_APACHE_POLARIS_SERVICE__LEVEL=DEBUG
            export QUARKUS_LOG_CATEGORY__ORG_APACHE_POLARIS_SERVICE_EXCEPTION__LEVEL=ERROR
            export QUARKUS_LOG_CATEGORY__IO_QUARKUS_HTTP_ACCESS_LOG__LEVEL=ERROR
            export QUARKUS_HTTP_PROXY_PROXY_ADDRESS_FORWARDING=true
            
            export POLARIS_FEATURES_ENABLE_CATALOG_FEDERATION=true
            export POLARIS_FEATURES_SUPPORTED_CATALOG_CONNECTION_TYPES="ICEBERG_REST,HIVE"
            export JAVA_OPTS_APPEND=-D"polaris.features.\\"ENABLE_CATALOG_FEDERATION\\"=true"
            """,
            kcConfig,
            String.join("\n", exports),
            gcpExport
        );
    }

    /**
     * Returns the GCP credentials, required only when deploying in GCP, else blank if absent.
     */
    private static String gcpCredentials(AfonPropertyProvider properties, String deploymentId) {
        return toCloud(deploymentId) == AfonCloud.GCP
               ? properties.getValue(GOOGLE_APPLICATION_CREDENTIALS)
               : properties.getValue(GOOGLE_APPLICATION_CREDENTIALS, "");
    }

    private static AfonCloud toCloud(String deploymentId) {
        return AfonCloud.valueOf(deploymentId.toUpperCase());
    }

    /**
     * Returns the Polaris db name created using the Polaris domain name (with '.' -> '_').
     *
     * @param properties
     * @param deploymentId
     * @return The Polaris db name "polaris_db_<domain_name_with_no_dots>"
     */
    private static String polarisDbName(AfonPropertyProvider properties, String deploymentId) {
        return String.format("polaris_db_%s", polarisDomainName(properties, deploymentId).replace(".", "_"));
    }

    static String polarisDomainName(AfonPropertyProvider properties, String deploymentId) {
        switch (toCloud(deploymentId)) {
            case AWS:
                return properties.getValue(AWS_POLARIS_DOMAIN_NAME);
            case AZURE:
                return properties.getValue(AZURE_POLARIS_DOMAIN_NAME);
            case GCP:
                return properties.getValue(GCP_POLARIS_DOMAIN_NAME);
            default:
                throw new IllegalArgumentException(deploymentId);
        }
    }

    /**
     * The OIDC settings of the Polaris: a Data Provider's, which has an audience and an {@code acr} that it requires, checks that the token is issued by the
     * identity of its issuer URL, for its audience, with that {@code acr}, and takes the roles from the project that the token names; any other checks
     * only that the token is of its realm
     */
    private static @NonNull String kcExports(AfonPropertyProvider properties, AfonCloud cloud) {
        String kcHost = properties.getOidcDomainName(cloud);
        String url    = KeyCloakConfigurer.internalRealmUrl(kcHost, "https");
        String issuer = properties.getOidcIssuerUrl(cloud);
        return ProjectTrust.of(properties)
                           .map(trust -> trustExports(url, new KeyCloakHelper.Trust(issuer, trust.audience(), trust.acr(), "project")))
                           .orElseGet(() -> toExports(KeyCloakHelper.polarisOidcEnv(url, issuer)));
    }

    /**
     * The exports of a Data Provider's Polaris, which the pod sources in a shell: what the trust adds to the settings of any other Polaris is single-quoted, as
     * the regex {@code (.+)} would be an array, and the {@code $1} of the replacement would be empty, unquoted.  The other settings are written as they are for
     * any other Polaris.
     */
    static @NonNull String trustExports(String url, KeyCloakHelper.Trust trust) {
        Map<String, String> base    = KeyCloakHelper.polarisOidcEnv(url, trust.issuer());
        Map<String, String> trusted = KeyCloakHelper.polarisOidcEnv(url, trust);
        Set<String> quoted = trusted.entrySet().stream().filter(e -> !e.getValue().equals(base.get(e.getKey()))).map(Map.Entry::getKey)
                                    .collect(Collectors.toSet());
        return toExports(trusted, quoted);
    }

    static @NonNull String toExports(Map<String, String> properties) {
        return toExports(properties, Set.of());
    }

    /**
     * @param quoted the names of the properties whose values are single-quoted
     */
    static @NonNull String toExports(Map<String, String> properties, Set<String> quoted) {
        return properties
            .entrySet().stream().map(x ->
                                         format(
                                             "export %s=%s", toEnvironmentVariable(x.getKey()),
                                             quoted.contains(x.getKey()) ? "'" + x.getValue().replace("'", "'\\''") + "'" : x.getValue())
            ).collect(Collectors.joining("\n"));
    }

    /**
     * @return the name of the environment variable that sets the property, as SmallRye Config reads it: the dots and the hyphens, and the brackets of an
     * index and the quotes of a key of a map, are underscores, so {@code mappings[0].regex} is {@code MAPPINGS_0__REGEX} and {@code required-claims."acr"}
     * is {@code REQUIRED_CLAIMS__ACR_}
     */
    public static String toEnvironmentVariable(String propertyName) {
        return propertyName
            .replace('.', '_')
            .replace('-', '_')
            .replace('[', '_')
            .replace(']', '_')
            .replace('"', '_')
            .toUpperCase(Locale.ROOT);
    }

    public Service deployPolaris(List<ITerraformDependable> eksDependOn) {
        List<ITerraformDependable> dependsOn = new ArrayList<>(eksDependOn);
        dependsOn.add(polarisDbInitJob);

        List<DeploymentSpecTemplateSpecVolume> volumes = List.of(
            DeploymentSpecTemplateSpecVolume
                .builder()
                .name(SECRET_VOLUME)
                .secret(DeploymentSpecTemplateSpecVolumeSecret
                            .builder()
                            .secretName(SECRET_NAME)
                            .build())
                .build());


        List<DeploymentSpecTemplateSpecContainerVolumeMount> mounts =
            List.of(DeploymentSpecTemplateSpecContainerVolumeMount
                        .builder()
                        .name(SECRET_VOLUME)
                        .mountPath(SECRETS_DIR)
                        .readOnly(true)
                        .build());

        List<String> commands = List.of(
            "/bin/bash",
            "-c",
            format(
                "source %s/%s && /opt/jboss/container/java/run/run-java.sh",
                SECRETS_DIR, POLARIS_ENV_FILE));
        DeploymentSpecTemplateSpecContainerReadinessProbe readinessProbe =
            DeploymentSpecTemplateSpecContainerReadinessProbe
                .builder()
                .httpGet(DeploymentSpecTemplateSpecContainerReadinessProbeHttpGet
                             .builder()
                             .path("/q/health")
                             .port(String.valueOf(MANAGEMENT_PORT))
                             .build())
                .initialDelaySeconds(30)
                .periodSeconds(10)
                .failureThreshold(6)
                .build();

        DeploymentSpecTemplateSpecContainer polarisContainer = DeploymentSpecTemplateSpecContainer
            .builder()
            .name("polaris")
            .image(images.polaris())
            .command(commands)
            .volumeMount(mounts)
            // named, for the monitoring to scrape /q/metrics on it
            .port(List.of(DeploymentSpecTemplateSpecContainerPort.builder()
                                                               .name(MANAGEMENT_PORT_NAME)
                                                               .containerPort(MANAGEMENT_PORT)
                                                               .build()))
            .readinessProbe(readinessProbe)
            .build();
        String              serviceAccount = null;
        Map<String, String> podLabels      = Map.of();
        if (workloadIdentityClientId != null) {
            // AKS workload identity: the webhook injects the token of this service account into pods that have the label,
            // which the federated credential of the app trusts, see AzureWorkloadIdentity
            ServiceAccount sa = ServiceAccount.Builder
                .create(this, "polarisServiceAccount")
                .dependsOn(cloudProvider.getDependables())
                .metadata(ServiceAccountMetadata.builder()
                                                .name(AzureWorkloadIdentity.SERVICE_ACCOUNT)
                                                .namespace(AzureWorkloadIdentity.NAMESPACE)
                                                .annotations(Map.of("azure.workload.identity/client-id", workloadIdentityClientId))
                                                .build())
                .build();
            dependsOn.add(sa);
            serviceAccount = AzureWorkloadIdentity.SERVICE_ACCOUNT;
            podLabels      = Map.of("azure.workload.identity/use", "true");
        }
        var polarisDeployment = CdkUtils.deploy(
            this,
            dependsOn,
            polarisLabels,
            List.of(polarisContainer),
            List.of(),
            volumes,
            "polaris",
            null,
            serviceAccount,
            podLabels);

        return configurePolarisService(polarisDeployment);
    }

    protected Service configurePolarisService(Deployment polarisDeployment) {
        return clusterIpService(
            List.of(polarisDeployment),
            polarisLabels,
            POLARIS_INTERNAL_SERVICE_NAME,
            List.of(polarisSpecPort),
            this,
            cloudProvider.getServiceAnnotations());
    }

}
