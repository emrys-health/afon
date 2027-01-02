package health.emrys.afon.config;

import health.emrys.afon.config.annotations.PropertyInfo;
import health.emrys.afon.config.annotations.RequiredBy;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

import static health.emrys.afon.config.StackComponentId.*;

/**
 * Enum representing each property supported by Afon.   The property then becomes strongly-typed.
 */
public enum AfonProperty {

    @PropertyInfo(value = "name of the env, which other values derive from", required = true)
    ENV_NAME("ENV_NAME"),
    @PropertyInfo(value = "name of the Kubernetes cluster", required = true)
    CLUSTER_NAME("CLUSTER_NAME"),
    @PropertyInfo(value = "how long to wait for DNS", defaultTo = "20m")
    DNS_WAIT_TIMEOUT("DNS_WAIT_TIMEOUT"),
    /** How long tofu is given to exit, saving its state, when the run is interrupted, before it is killed.  Defaults to 5m. */
    @PropertyInfo(value = "how long tofu has to stop when interrupted", defaultTo = "5m")
    TOFU_STOP_TIMEOUT("TOFU_STOP_TIMEOUT"),
    /**
     * Whether the secrets of the env are kept in the secret store of the cloud, rather than in files, see {@link SecretFiles}.
     */
    @PropertyInfo(value = "keeps secrets in the store", defaultTo = "false")
    SECRETS_STORE_ENABLED("SECRETS_STORE_ENABLED"),
    /** Whether the tofu state and plans of the env are encrypted with its key, see {@link TofuEncryption}. */
    @PropertyInfo(value = "encrypts tofu state and plans", defaultTo = "false")
    TOFU_ENCRYPTION_ENABLED("TOFU_ENCRYPTION_ENABLED"),
    /**
     * Where the tofu output goes, one of "console" (logged and System.out) or "logger" (only logged). Defaults to "logger".  "console" writes to
     * System.out only if the console logging, {@code AFON_LOGGING_CONSOLE}, is above INFO, eg OFF, as otherwise the logger puts each line there.
     */
    @PropertyInfo(value = "where the tofu output goes: console or logger", defaultTo = "logger")
    TOFU_OUTPUT("TOFU_OUTPUT"),
    /**
     * Whether manage-stack stores the tofu state and plan of a stack in the object storage of its cloud, see the command
     * cdktf-store: pushed after each deploy, successful or not, and deleted after each delete.  Defaults to false.
     */
    @PropertyInfo(value = "keeps the tofu state of each stack in object storage", defaultTo = "false")
    CDKTF_STORE_ENABLED("CDKTF_STORE_ENABLED"),
    /**
     * Whether manage-project-stack stores a project stack, its definition, config and tofu states, in the object storage of its cloud, see the
     * command project-store: pushed after each up, down or nightly, successful or not.  Defaults to false.
     */
    @PropertyInfo(value = "keeps a project stack in object storage", defaultTo = "false")
    PROJECT_STORE_ENABLED("PROJECT_STORE_ENABLED"),

    /**
     * Name of the {@code SparkCluster}, from which the Spark operator names the master and the workers, {@code <name>-master} and
     * {@code <name>-worker}.  A lowercase DNS label.  Optional: {@code spark} when blank or unset.  Changing it on a deployed stack
     * replaces the Spark cluster and the Spark Connect server on the next deploy.
     */
    @PropertyInfo(value = "name of the Spark cluster", defaultTo = "spark", usedBy = SPARK)
    SPARK_CLUSTER_NAME("SPARK_CLUSTER_NAME"),

    /**
     * How long the Spark operator waits for the Spark Connect driver to start before it gives up for good, eg {@code 30m}.  Optional:
     * {@code 5m}, the operator's own default, when blank or unset.  Changing it on a deployed stack replaces the Spark Connect
     * server on the next deploy.
     */
    @PropertyInfo(value = "how long the Spark Connect driver has to start", defaultTo = "5m", usedBy = SPARK)
    SPARK_DRIVER_START_TIMEOUT("SPARK_DRIVER_START_TIMEOUT"),

    /** Selects which theme under afon-theme's {@code themes/<name>/} to deploy. Defaults to "emrys-afon". */
    @PropertyInfo(value = "branding theme of Keycloak and Guacamole", defaultTo = "emrys-afon", usedBy = {KEYCLOAK, JUPYTER})
    AFON_THEME("AFON_THEME"),

    /**
     * Registry the images of the Kyverno chart are pulled from, for every cloud, set as the chart's {@code global.image.registry}, which overrides
     * the registry of every image of the chart, so the registry must have them all, the {@code readiness-checker} included.  Optional: the
     * registry of the chart, {@code reg.kyverno.io}, when blank or unset.  Set it to {@code ghcr.io}, which has the same images, if
     * {@code reg.kyverno.io} is down.  The acceptance test of the signing uses it too.
     */
    @PropertyInfo(value = "registry that the Kyverno images are pulled from", defaultTo = "reg.kyverno.io", usedBy = KYVERNO)
    KYVERNO_IMAGE_REGISTRY("KYVERNO_IMAGE_REGISTRY"),

    // AWS
    @PropertyInfo(value = "AWS region", required = true)
    AWS_REGION("AWS_REGION"),
    @PropertyInfo(value = "AWS account", required = true)
    AWS_ACCOUNT_ID("AWS_ACCOUNT_ID"),
    @PropertyInfo(value = "access key of the Polaris service user", secret = true)
    @RequiredBy({POLARIS, GIT, MONITORING})
    AWS_ACCESS_KEY_ID("AWS_ACCESS_KEY_ID"),
    @PropertyInfo(value = "secret key of the Polaris service user", secret = true)
    @RequiredBy({POLARIS, GIT, MONITORING})
    AWS_SECRET_ACCESS_KEY("AWS_SECRET_ACCESS_KEY"),
    /**
     * Container registry for the images that are not first-party, for the
     * stacks of the cloud: {@code docker-image --sign} copies them to it and signs the copies, eg {@code <account>.dkr.ecr.<region>.amazonaws.com/emrys}.  Optional: the images cannot be signed without it.
     */
    @PropertyInfo(value = "registry that signed images are copied to", defaultTo = "images not signed")
    AWS_IMAGE_REGISTRY("AWS_IMAGE_REGISTRY"),
    /**
     * The admins of the cluster, besides the identity that deploys it: IAM user or role ARNs, separated by commas, eg
     * {@code arn:aws:iam::123456789012:role/aws-reserved/sso.amazonaws.com/AWSReservedSSO_Admin_1234}.  Each is given an EKS access entry with
     * {@code AmazonEKSClusterAdminPolicy}.  A team is given through a role it assumes, as EKS access entries do not take IAM groups.  Optional.
     */
    @PropertyInfo(value = "IAM users and roles that administer the EKS cluster, besides the deployer", defaultTo = "only the deployer")
    AWS_CLUSTER_ADMINS("AWS_CLUSTER_ADMINS"),
    /**
     * Reference of the cosign key that signs the images, as {@code cosign sign --key} takes it, eg {@code awskms:///alias/afon-image-signing}.  Only the deployer role
     * can use the key.  Optional: the images cannot be signed without it.
     */
    @PropertyInfo(value = "cosign key that signs the images", defaultTo = "images not signed")
    AWS_COSIGN_KEY("AWS_COSIGN_KEY"),
    /**
     * PEM public key of {@link #AWS_COSIGN_KEY}, which Kyverno verifies the signatures of the images with, so that the cluster needs
     * neither the KMS nor a transparency log.  Its base64, without the lines that begin and end the PEM, ie a single word, as the shell reads the config too, see {@code docker-image --public-key}.  Optional: Kyverno
     * deploys with no image policy when it is empty.
     */
    @PropertyInfo(value = "public key that Kyverno verifies images with", defaultTo = "no image policy", usedBy = KYVERNO)
    AWS_COSIGN_PUBLIC_KEY("AWS_COSIGN_PUBLIC_KEY"),
    /**
     * Comma-separated namespaces in which Kyverno rejects the pods that have an image that is not signed, see
     * {@code KyvernoComponent}; in the others it only records them.  Optional: none, ie only audited.
     */
    @PropertyInfo(value = "namespaces that reject unsigned images", defaultTo = "audit only", usedBy = KYVERNO)
    AWS_IMAGE_POLICY_ENFORCED_NAMESPACES("AWS_IMAGE_POLICY_ENFORCED_NAMESPACES"),
    @PropertyInfo("role for Glue catalogs")
    @RequiredBy(value = POLARIS, whenCatalogType = "glue")
    AWS_GLUE_ROLE_ARN("AWS_GLUE_ROLE_ARN"),
    @PropertyInfo("role that vends access to the S3 catalogs")
    @RequiredBy(value = POLARIS, whenCatalogType = {"internal", "external"})
    AWS_S3_ROLE_ARN("AWS_S3_ROLE_ARN"),
    @PropertyInfo("domain name of Polaris")
    @RequiredBy(POLARIS)
    AWS_POLARIS_DOMAIN_NAME("AWS_POLARIS_DOMAIN_NAME"),
    @PropertyInfo("domain name of Jupyter")
    @RequiredBy(JUPYTER)
    AWS_JUPYTER_DOMAIN_NAME("AWS_JUPYTER_DOMAIN_NAME"),
    /** Domain of the KeyCloak that the AWS stacks deploy.  Optional: {@code OIDC_DOMAIN_NAME} when blank or unset. */
    @PropertyInfo(value = "a Keycloak of the cloud's own", defaultTo = "OIDC_DOMAIN_NAME", usedBy = {KEYCLOAK, POLARIS, JUPYTER})
    AWS_OIDC_DOMAIN_NAME("AWS_OIDC_DOMAIN_NAME"),
    /**
     * Whether the AWS stacks otherwise deploying their own KeyCloak use instead the one at
     * {@code OIDC_DOMAIN_NAME} that the identity stack of the cloud deploys.  Optional: {@code false} when unset.
     */
    @PropertyInfo(value = "use the Keycloak of the identity stack", defaultTo = "false", usedBy = {KEYCLOAK, POLARIS})
    AWS_KEYCLOAK_EXTERNAL("AWS_KEYCLOAK_EXTERNAL"),
    /** Elastic IP that all outbound cluster traffic egresses from.  Optional: a new one is allocated when unset. */
    @PropertyInfo(value = "pins the egress IP of the cluster", defaultTo = "allocated by the cloud")
    AWS_EGRESS_IP("AWS_EGRESS_IP"),
    /**
     * Elastic IP that the outbound traffic of the identity stack's cluster, ie that of Keycloak alone, leaves from, in place of
     * {@link #AWS_EGRESS_IP}, which the other stacks hold, so that both run side by side.  Optional: allocated when unset.
     * A project stack's identity uses its {@link #AWS_EGRESS_IP}.
     */
    @PropertyInfo(value = "pins the egress IP of the Keycloak stack", defaultTo = "allocated by the cloud")
    AWS_KEYCLOAK_EGRESS_IP("AWS_KEYCLOAK_EGRESS_IP"),
    /**
     * EKS node group, as comma-separated {@code key:value} pairs, eg {@code instanceType:r6i.2xlarge,nodeCount:3}, see
     * {@code AwsCloudProvider}.  Optional: the defaults of each key when unset.
     */
    @PropertyInfo(value = "size of the EKS node group", defaultTo = "r6i.xlarge x 3")
    AWS_EKS_NODE_POOL("AWS_EKS_NODE_POOL"),
    @PropertyInfo(value = "restricts who can reach Polaris", defaultTo = "open to all", usedBy = POLARIS)
    AWS_POLARIS_ALLOWED_CIDRS("AWS_POLARIS_ALLOWED_CIDRS"),
    /**
     * Comma-separated IP addresses or CIDRs, eg {@code 203.0.113.7,198.51.100.0/24}, that alone may reach the admin side of the KeyCloak of the
     * aws stacks through its ingress, plus the cluster's own addresses.  Optional: KeyCloak is open to all when unset.
     */
    @PropertyInfo(value = "restricts who can reach the Keycloak admin", defaultTo = "open to all", usedBy = KEYCLOAK)
    AWS_KEYCLOAK_ALLOWED_CIDRS("AWS_KEYCLOAK_ALLOWED_CIDRS"),
    /**
     * S3 bucket that Fluent Bit ships Polaris' console logs to, under {@code polaris/<cluster>/}, so that they
     * outlive the cluster.  Optional: no logs are shipped when unset.
     */
    @PropertyInfo(value = "keeps the logs of Polaris", defaultTo = "not shipped", usedBy = LOGGING)
    AWS_POLARIS_LOG_BUCKET("AWS_POLARIS_LOG_BUCKET"),
    /** S3 bucket that Loki keeps the logs of the cluster in, used for nothing else. */
    @PropertyInfo("storage of the logs")
    @RequiredBy(MONITORING)
    AWS_LOKI_BUCKET("AWS_LOKI_BUCKET"),
    /** The bucket of the project stack's audit trail, made outside the stacks so that deleting them keeps it.  Set for a project stack. */
    @PropertyInfo(value = "audit trail of a project", report = false)
    AWS_AUDIT_BUCKET("AWS_AUDIT_BUCKET"),
    /** S3 bucket that Gitea keeps its LFS objects, attachments, packages etc in, under {@code gitea/<cluster>/}. */
    @PropertyInfo("storage of Gitea")
    @RequiredBy(GIT)
    AWS_GITEA_BUCKET("AWS_GITEA_BUCKET"),

    // GCP
    /** Project stack the GCP stacks are deployed into, eg {@code afon-core}.  Required for the GCP stacks. */
    @PropertyInfo(value = "GCP project", required = true)
    GCP_PROJECT_ID("GCP_PROJECT_ID"),
    @PropertyInfo(value = "GCP region", required = true)
    GCP_REGION("GCP_REGION"),
    @PropertyInfo("service account of the GCS catalogs")
    @RequiredBy(value = POLARIS, whenCatalogType = {"internal", "external"})
    GCP_SERVICE_ACCOUNT("GCP_SERVICE_ACCOUNT"),
    @PropertyInfo(value = "user that may impersonate the service account", defaultTo = "none")
    GCP_USER_ACCOUNT("GCP_USER_ACCOUNT"),
    @PropertyInfo(value = "credentials for Polaris and Loki", secret = true)
    @RequiredBy({POLARIS, MONITORING})
    GOOGLE_APPLICATION_CREDENTIALS("GOOGLE_APPLICATION_CREDENTIALS"),
    @PropertyInfo("domain name of Polaris")
    @RequiredBy(POLARIS)
    GCP_POLARIS_DOMAIN_NAME("GCP_POLARIS_DOMAIN_NAME"),
    @PropertyInfo("domain name of Jupyter")
    @RequiredBy(JUPYTER)
    GCP_JUPYTER_DOMAIN_NAME("GCP_JUPYTER_DOMAIN_NAME"),
    /** Domain of the KeyCloak that the GCP stacks deploy.  Optional: {@code OIDC_DOMAIN_NAME} when blank or unset. */
    @PropertyInfo(value = "a Keycloak of the cloud's own", defaultTo = "OIDC_DOMAIN_NAME", usedBy = {KEYCLOAK, POLARIS, JUPYTER})
    GCP_OIDC_DOMAIN_NAME("GCP_OIDC_DOMAIN_NAME"),
    /**
     * Comma-separated CIDRs admitted to Polaris' nginx ingress, plus the cluster's own addresses.  Optional: Polaris is open to
     * all when unset.
     */
    @PropertyInfo(value = "restricts who can reach Polaris", defaultTo = "open to all", usedBy = POLARIS)
    GCP_POLARIS_ALLOWED_CIDRS("GCP_POLARIS_ALLOWED_CIDRS"),
    /**
     * Comma-separated IP addresses or CIDRs, eg {@code 203.0.113.7,198.51.100.0/24}, that alone may reach the admin side of the KeyCloak of the
     * gcp stacks through its ingress, plus the cluster's own addresses.  Optional: KeyCloak is open to all when unset.
     */
    @PropertyInfo(value = "restricts who can reach the Keycloak admin", defaultTo = "open to all", usedBy = KEYCLOAK)
    GCP_KEYCLOAK_ALLOWED_CIDRS("GCP_KEYCLOAK_ALLOWED_CIDRS"),
    /**
     * Address of a regional, external static IP created beforehand in {@link #GCP_PROJECT_ID} and {@link #GCP_REGION}, that all
     * outbound cluster traffic egresses from, through the Cloud NAT.  Optional: Google allocates the addresses when unset.
     */
    @PropertyInfo(value = "pins the egress IP of the cluster", defaultTo = "allocated by the cloud")
    GCP_EGRESS_IP("GCP_EGRESS_IP"),
    /**
     * Static IP that the outbound traffic of the identity stack's cluster, ie that of Keycloak alone, leaves from, in place of
     * {@link #GCP_EGRESS_IP}, which the other stacks hold, so that both run side by side.  Optional: allocated when unset.
     * A project stack's identity uses its {@link #GCP_EGRESS_IP}.
     */
    @PropertyInfo(value = "pins the egress IP of the Keycloak stack", defaultTo = "allocated by the cloud")
    GCP_KEYCLOAK_EGRESS_IP("GCP_KEYCLOAK_EGRESS_IP"),
    /**
     * Whether the Polaris TLS cert cached in Secret Manager is restored on deploy.  Defaults to false.
     * A plain switch, unlike {@link #AZURE_KEY_VAULT_NAME}: Secret Manager has no named vault, its secrets live
     * directly in the project stack {@link #GCP_PROJECT_ID}.
     */
    @PropertyInfo(value = "caches the TLS cert in Secret Manager", defaultTo = "false")
    GCP_SECRETS_ENABLED("GCP_SECRETS_ENABLED"),
    /**
     * Container registry for the images that are not first-party, for the
     * stacks of the cloud: {@code docker-image --sign} copies them to it and signs the copies, eg {@code <region>-docker.pkg.dev/<project-stack>/emrys}.  Optional: the images cannot be signed without it.
     */
    @PropertyInfo(value = "registry that signed images are copied to", defaultTo = "images not signed")
    GCP_IMAGE_REGISTRY("GCP_IMAGE_REGISTRY"),
    /**
     * Reference of the cosign key that signs the images, as {@code cosign sign --key} takes it, eg {@code gcpkms://projects/<p>/locations/<l>/keyRings/<r>/cryptoKeys/<k>}.  Only the deployer role
     * can use the key.  Optional: the images cannot be signed without it.
     */
    @PropertyInfo(value = "cosign key that signs the images", defaultTo = "images not signed")
    GCP_COSIGN_KEY("GCP_COSIGN_KEY"),
    /**
     * PEM public key of {@link #GCP_COSIGN_KEY}, which Kyverno verifies the signatures of the images with, so that the cluster needs
     * neither the KMS nor a transparency log.  Its base64, without the lines that begin and end the PEM, ie a single word, as the shell reads the config too, see {@code docker-image --public-key}.  Optional: Kyverno
     * deploys with no image policy when it is empty.
     */
    @PropertyInfo(value = "public key that Kyverno verifies images with", defaultTo = "no image policy", usedBy = KYVERNO)
    GCP_COSIGN_PUBLIC_KEY("GCP_COSIGN_PUBLIC_KEY"),
    /**
     * Comma-separated namespaces in which Kyverno rejects the pods that have an image that is not signed, see
     * {@code KyvernoComponent}; in the others it only records them.  Optional: none, ie only audited.
     */
    @PropertyInfo(value = "namespaces that reject unsigned images", defaultTo = "audit only", usedBy = KYVERNO)
    GCP_IMAGE_POLICY_ENFORCED_NAMESPACES("GCP_IMAGE_POLICY_ENFORCED_NAMESPACES"),
    /**
     * Whether the GKE cluster has Workload Identity, which gives each Kubernetes service account that is bound to a Google one its identity, in
     * place of that of the node, which the pods then cannot use.  The Kyverno of a stack reads the signatures from the Artifact Registry of
     * {@code GCP_IMAGE_REGISTRY} as such an account.  Optional: {@code false} when empty, ie the pods have the service account of the node.
     * It is never inferred from {@code GCP_IMAGE_REGISTRY}.
     */
    @PropertyInfo(value = "Workload Identity on the GKE cluster", defaultTo = "false")
    GCP_WORKLOAD_IDENTITY("GCP_WORKLOAD_IDENTITY"),
    /** GCS bucket that Gitea keeps its LFS objects, attachments, packages etc in, under {@code gitea/<cluster>/}. */
    @PropertyInfo("storage of Gitea")
    @RequiredBy(GIT)
    GCP_GITEA_BUCKET("GCP_GITEA_BUCKET"),
    /**
     * Access id of the HMAC key of the service account, with which Gitea reaches {@link #GCP_GITEA_BUCKET}: Gitea has no GCS client of
     * its own, so it goes through GCS' S3 compatible API, which only takes HMAC keys, as the AWS access key id and secret.  The log
     * shipper of Polaris, which goes the same way, uses it too, as it is the key of the service account.
     */
    @PropertyInfo(value = "HMAC key id to reach GCS", secret = true)
    @RequiredBy(GIT)
    @RequiredBy(value = LOGGING, whenSet = "GCP_POLARIS_LOG_BUCKET")
    GCP_HMAC_ACCESS_ID("GCP_HMAC_ACCESS_ID"),
    /** Secret of the HMAC key of {@link #GCP_HMAC_ACCESS_ID}, which GCP shows only when the key is created. */
    @PropertyInfo(value = "HMAC secret to reach GCS", secret = true)
    @RequiredBy(GIT)
    @RequiredBy(value = LOGGING, whenSet = "GCP_POLARIS_LOG_BUCKET")
    GCP_HMAC_SECRET("GCP_HMAC_SECRET"),
    /**
     * Whether the GCP stacks otherwise deploying their own KeyCloak use instead the one at
     * {@code OIDC_DOMAIN_NAME} that the identity stack of the cloud deploys.  Optional: {@code false} when unset.
     */
    @PropertyInfo(value = "use the Keycloak of the identity stack", defaultTo = "false", usedBy = {KEYCLOAK, POLARIS})
    GCP_KEYCLOAK_EXTERNAL("GCP_KEYCLOAK_EXTERNAL"),
    /**
     * GCS bucket that Polaris' logs are shipped to, with the HMAC key of {@link #GCP_HMAC_ACCESS_ID}.  Optional: Polaris' logs are
     * not shipped without it.
     */
    @PropertyInfo(value = "keeps the logs of Polaris", defaultTo = "not shipped", usedBy = LOGGING)
    GCP_POLARIS_LOG_BUCKET("GCP_POLARIS_LOG_BUCKET"),
    /** GCS bucket that Loki keeps the logs of the cluster in, used for nothing else. */
    @PropertyInfo("storage of the logs")
    @RequiredBy(MONITORING)
    GCP_LOKI_BUCKET("GCP_LOKI_BUCKET"),
    /** The bucket of the project stack's audit trail, made outside the stacks so that deleting them keeps it.  Set for a project stack. */
    @PropertyInfo(value = "audit trail of a project", report = false)
    GCP_AUDIT_BUCKET("GCP_AUDIT_BUCKET"),
    /**
     * GKE node pool, as comma-separated {@code key:value} pairs, eg {@code machineType:e2-standard-4,nodeCount:1}, see
     * {@code GcpCloudProvider}.  Optional: the defaults of each key when unset.
     */
    @PropertyInfo(value = "size of the GKE node pool", defaultTo = "e2-medium x 2 per zone")
    GCP_GKE_NODE_POOL("GCP_GKE_NODE_POOL"),

    // AZURE
    @PropertyInfo(value = "Azure subscription", required = true)
    AZURE_SUBSCRIPTION("AZURE_SUBSCRIPTION"),
    @PropertyInfo(value = "Azure region", required = true)
    AZURE_REGION("AZURE_REGION"),
    @PropertyInfo(value = "Azure resource group", required = true)
    AZURE_RESOURCE_GROUP("AZURE_RESOURCE_GROUP"),
    /**
     * Container registry for the images that are not first-party, for the
     * stacks of the cloud: {@code docker-image --sign} copies them to it and signs the copies, eg {@code <name>.azurecr.io/emrys}.  Optional: the images cannot be signed without it.
     */
    @PropertyInfo(value = "registry that signed images are copied to", defaultTo = "images not signed")
    AZURE_IMAGE_REGISTRY("AZURE_IMAGE_REGISTRY"),
    /**
     * The admins of the cluster, besides the identity that deploys it, separated by commas: users, groups or service principals, each by its user principal
     * name, email, display name, client id or object id, eg {@code platform-team,someone@example.com}.  Each is given "Azure Kubernetes Service RBAC Cluster
     * Admin" on the cluster, by its object id, which the stack finds with the az login.  Optional.
     */
    @PropertyInfo(value = "users, groups and service principals that administer the AKS cluster, besides the deployer", defaultTo = "only the deployer")
    AZURE_CLUSTER_ADMINS("AZURE_CLUSTER_ADMINS"),
    /**
     * Reference of the cosign key that signs the images, as {@code cosign sign --key} takes it, eg {@code azurekms://<vault>.vault.azure.net/<key>}.  Only the deployer role
     * can use the key.  Optional: the images cannot be signed without it.
     */
    @PropertyInfo(value = "cosign key that signs the images", defaultTo = "images not signed")
    AZURE_COSIGN_KEY("AZURE_COSIGN_KEY"),
    /**
     * PEM public key of {@link #AZURE_COSIGN_KEY}, which Kyverno verifies the signatures of the images with, so that the cluster needs
     * neither the KMS nor a transparency log.  Its base64, without the lines that begin and end the PEM, ie a single word, as the shell reads the config too, see {@code docker-image --public-key}.  Optional: Kyverno
     * deploys with no image policy when it is empty.
     */
    @PropertyInfo(value = "public key that Kyverno verifies images with", defaultTo = "no image policy", usedBy = KYVERNO)
    AZURE_COSIGN_PUBLIC_KEY("AZURE_COSIGN_PUBLIC_KEY"),
    /**
     * Comma-separated namespaces in which Kyverno rejects the pods that have an image that is not signed, see
     * {@code KyvernoComponent}; in the others it only records them.  Optional: none, ie only audited.
     */
    @PropertyInfo(value = "namespaces that reject unsigned images", defaultTo = "audit only", usedBy = KYVERNO)
    AZURE_IMAGE_POLICY_ENFORCED_NAMESPACES("AZURE_IMAGE_POLICY_ENFORCED_NAMESPACES"),
    @PropertyInfo(value = "Key Vault of the TLS cert, secrets and tofu key", defaultTo = "not cached")
    AZURE_KEY_VAULT_NAME("AZURE_KEY_VAULT_NAME"),
    @PropertyInfo(value = "CA account, only to issue certs with digicert or globalsign", secret = true, report = false)
    AZURE_CA_ID("AZURE_CA_ID"),
    @PropertyInfo(value = "CA password, only to issue certs with digicert or globalsign", secret = true, report = false)
    AZURE_CA_PASSWORD("AZURE_CA_PASSWORD"),
    @PropertyInfo("domain name of Polaris")
    @RequiredBy(POLARIS)
    AZURE_POLARIS_DOMAIN_NAME("AZURE_POLARIS_DOMAIN_NAME"),
    @PropertyInfo("domain name of Jupyter")
    @RequiredBy(JUPYTER)
    AZURE_JUPYTER_DOMAIN_NAME("AZURE_JUPYTER_DOMAIN_NAME"),
    /** Domain of the KeyCloak that the AZURE stacks deploy.  Optional: {@code OIDC_DOMAIN_NAME} when blank or unset. */
    @PropertyInfo(value = "a Keycloak of the cloud's own", defaultTo = "OIDC_DOMAIN_NAME", usedBy = {KEYCLOAK, POLARIS, JUPYTER})
    AZURE_OIDC_DOMAIN_NAME("AZURE_OIDC_DOMAIN_NAME"),
    @PropertyInfo(value = "restricts who can reach Polaris", defaultTo = "open to all", usedBy = POLARIS)
    AZURE_POLARIS_ALLOWED_CIDRS("AZURE_POLARIS_ALLOWED_CIDRS"),
    /**
     * Comma-separated IP addresses or CIDRs, eg {@code 203.0.113.7,198.51.100.0/24}, that alone may reach the admin side of the KeyCloak of the
     * azure stacks through its ingress, plus the cluster's own addresses.  Optional: KeyCloak is open to all when unset.
     */
    @PropertyInfo(value = "restricts who can reach the Keycloak admin", defaultTo = "open to all", usedBy = KEYCLOAK)
    AZURE_KEYCLOAK_ALLOWED_CIDRS("AZURE_KEYCLOAK_ALLOWED_CIDRS"),
    /**
     * Public IP address, of a Standard, static public IP created beforehand in {@link #AZURE_RESOURCE_GROUP}, that all outbound
     * cluster traffic egresses from.  Optional: Azure allocates one when unset.
     */
    @PropertyInfo(value = "pins the egress IP of the cluster", defaultTo = "allocated by the cloud")
    AZURE_EGRESS_IP("AZURE_EGRESS_IP"),
    /**
     * Public IP that the outbound traffic of the identity stack's cluster, ie that of Keycloak alone, leaves from, in place of
     * {@link #AZURE_EGRESS_IP}, which the other stacks hold, so that both run side by side.  Optional: allocated when unset.
     * A project stack's identity uses its {@link #AZURE_EGRESS_IP}.
     */
    @PropertyInfo(value = "pins the egress IP of the Keycloak stack", defaultTo = "allocated by the cloud")
    AZURE_KEYCLOAK_EGRESS_IP("AZURE_KEYCLOAK_EGRESS_IP"),
    @PropertyInfo("storage account of the catalogs")
    @RequiredBy({POLARIS, MONITORING})
    AZURE_STORAGE_ACCOUNT("AZURE_STORAGE_ACCOUNT"),
    /**
     * Blob container, of the storage account of {@link #AZURE_CONNECTION_STRING}, that Gitea keeps its LFS objects,
     * attachments, packages etc in, under {@code gitea/<cluster>/}.
     */
    @PropertyInfo("storage of Gitea")
    @RequiredBy(GIT)
    AZURE_GITEA_BUCKET("AZURE_GITEA_BUCKET"),
    @PropertyInfo(value = "token, only to use Databricks", secret = true, report = false)
    AZURE_DATABRICKS_TOKEN("AZURE_DATABRICKS_TOKEN"),

    @PropertyInfo(value = "roles that may manage role assignments", defaultTo = "those of rbac.sh")
    AZURE_GRANT_ROLES("AZURE_GRANT_ROLES"),
    @PropertyInfo(value = "Azure tenant", secret = true)
    @RequiredBy(POLARIS)
    AZURE_TENANT_ID("AZURE_TENANT_ID"),
    @PropertyInfo(value = "app registration", secret = true)
    @RequiredBy(POLARIS)
    AZURE_APP_ID("AZURE_APP_ID"),
    /** Secret of the app registration.  Required unless {@link #AZURE_WORKLOAD_IDENTITY} is {@code true}, when it is ignored. */
    @PropertyInfo(value = "secret of the app registration", secret = true)
    @RequiredBy(value = POLARIS, unlessTrue = "AZURE_WORKLOAD_IDENTITY")
    AZURE_APP_SECRET("AZURE_APP_SECRET"),
    /**
     * Whether the app registration has a federated credential, that trusts the OIDC issuer of the AKS cluster, instead of
     * {@link #AZURE_APP_SECRET}.  Then the Polaris pod runs under a service account that AKS workload identity exchanges for a
     * token of the app.  Optional: {@code false} when unset.
     */
    @PropertyInfo(value = "federated credential instead of an app secret", defaultTo = "false", secret = true, usedBy = POLARIS)
    AZURE_WORKLOAD_IDENTITY("AZURE_WORKLOAD_IDENTITY"),
    @PropertyInfo(value = "service principal of the app", secret = true)
    AZURE_SP_ID("AZURE_SP_ID"),
    @PropertyInfo(value = "connection string of the storage account", secret = true)
    @RequiredBy({MONITORING, GIT})
    AZURE_CONNECTION_STRING("AZURE_CONNECTION_STRING"),
    @PropertyInfo(value = "resource providers that tofu registers", defaultTo = "core")
    AZURE_RESOURCE_PROVIDER_REGISTRATIONS("AZURE_RESOURCE_PROVIDER_REGISTRATIONS"),
    @PropertyInfo(value = "size of the AKS node pool", defaultTo = "Standard_D2s_v3 x 3")
    AZURE_AKS_NODE_POOL("AZURE_AKS_NODE_POOL"),
    /**
     * Whether the Azure stacks otherwise deploying their own KeyCloak use instead the one at
     * {@code OIDC_DOMAIN_NAME} that the identity stack of the cloud deploys.  Optional: {@code false} when unset.
     */
    @PropertyInfo(value = "use the Keycloak of the identity stack", defaultTo = "false", usedBy = {KEYCLOAK, POLARIS})
    AZURE_KEYCLOAK_EXTERNAL("AZURE_KEYCLOAK_EXTERNAL"),
    @PropertyInfo(value = "keeps the logs of Polaris", defaultTo = "not shipped", usedBy = LOGGING)
    AZURE_POLARIS_LOG_BUCKET("AZURE_POLARIS_LOG_BUCKET"),
    /** Blob container, of the storage account of {@link #AZURE_CONNECTION_STRING}, that Loki keeps the logs of the cluster in, used for nothing else. */
    @PropertyInfo("storage of the logs")
    @RequiredBy(MONITORING)
    AZURE_LOKI_BUCKET("AZURE_LOKI_BUCKET"),
    /** The bucket of the project stack's audit trail, made outside the stacks so that deleting them keeps it.  Set for a project stack. */
    @PropertyInfo(value = "audit trail of a project", report = false)
    AZURE_AUDIT_BUCKET("AZURE_AUDIT_BUCKET"),

    // OIDC provider (client-facing; any IdentityProvider implementation)
    @PropertyInfo("domain name of the identity provider")
    @RequiredBy(value = {KEYCLOAK, POLARIS, JUPYTER}, unlessSet = "{CLOUD}_OIDC_DOMAIN_NAME")
    OIDC_DOMAIN_NAME("OIDC_DOMAIN_NAME"),
    @PropertyInfo(value = "protocol of the identity provider", defaultTo = "https", usedBy = {KEYCLOAK, POLARIS, JUPYTER})
    OIDC_PROTOCOL("OIDC_PROTOCOL"),
    /** Issuer URL of the KeyCloak of any cloud without its own.  Optional: derived from the domain name when unset. */
    @PropertyInfo("issuer URL of the identity provider")
    @RequiredBy(POLARIS)
    OIDC_ISSUER_URL("OIDC_ISSUER_URL"),
    /** The client of the project stack's TRE, eg {@code xyz-yyyy-nnnn-tre}, whose audience the TRE's consumers require.  Set for a project stack. */
    @PropertyInfo("audience of the TRE tokens of a project")
    @RequiredBy(value = POLARIS, whenTrue = "OIDC_REQUIRE_TRUST")
    OIDC_AUDIENCE("OIDC_AUDIENCE"),
    /** The client of the project stack's Git, eg {@code xyz-yyyy-nnnn-git}, whose audience its Git requires.  Set for a project stack. */
    @PropertyInfo(value = "audience of the Git tokens of a project", report = false)
    OIDC_GIT_AUDIENCE("OIDC_GIT_AUDIENCE"),
    /**
     * The value of the {@code acr} (authentication context class reference) claim of a token, which says how strongly the user authenticated,
     * that proves a second factor (MFA), eg {@code mfa}, and which every consumer of a project stack's tokens requires.  Set for a project stack.
     */
    @PropertyInfo("acr claim that proves MFA")
    @RequiredBy(value = POLARIS, whenTrue = "OIDC_REQUIRE_TRUST")
    OIDC_ACR("OIDC_ACR"),
    /** The claim of a token naming its project stack, a list of exactly one.  Optional: {@code project} when unset. */
    @PropertyInfo(value = "claim naming the project of a token", defaultTo = "project", report = false)
    OIDC_PROJECT_CLAIM("OIDC_PROJECT_CLAIM"),
    /** The claim of a token naming its user, by their immutable id.  Optional: {@code polaris_principal} when unset. */
    @PropertyInfo(value = "claim naming the user of a token", defaultTo = "polaris_principal", report = false)
    OIDC_USER_CLAIM("OIDC_USER_CLAIM"),
    /**
     * Whether a stack refuses to deploy unless it can check the audience and the {@code acr} of the tokens it takes, {@code true} to refuse, which
     * makes {@link #OIDC_AUDIENCE} and {@link #OIDC_ACR} required.  Optional: off when unset or not {@code true}, when a stack that does not set
     * them checks only that a token is of the realm, as a test env does.
     */
    @PropertyInfo(value = "refuses to deploy without audience and acr", defaultTo = "false")
    OIDC_REQUIRE_TRUST("OIDC_REQUIRE_TRUST"),

    // Project stack (set by manage-project-stack from project.yaml, see FileProjectStackProvider)
    /** The project stack's immutable id, eg {@code xyz-yyyy-nnnn}, which names its clients, group and principal role.  Set for a project stack. */
    @PropertyInfo(value = "id of the project stack", report = false)
    PROJECT_ID("PROJECT_ID"),
    /**
     * The email of the smoke member, to sign in as in the smoke tests, which test the project stack's TRE as a member uses it: the first of the {@code smokeMembers} of
     * {@code project.yaml}.  Set for a project stack's TRE that lists any, and not otherwise.
     */
    @PropertyInfo(value = "member that the smoke tests sign in as", report = false)
    SMOKE_MEMBER("SMOKE_MEMBER"),
    /** The time of the nightly teardown of the project stack's TRE, as {@code HH:mm}.  Optional: the TRE is not torn down nightly when unset. */
    @PropertyInfo(value = "nightly teardown of a project TRE", report = false)
    TRE_TEARDOWN_TIME("TRE_TEARDOWN_TIME"),
    /** The time zone of {@link #TRE_TEARDOWN_TIME}.  Optional: {@code Europe/London} when unset. */
    @PropertyInfo(value = "time zone of the teardown", defaultTo = "Europe/London", report = false)
    TRE_TEARDOWN_TIME_ZONE("TRE_TEARDOWN_TIME_ZONE"),

    // Keycloak (self-hosted OIDC provider deployment, via KeyCloakConfig)
    /**
     * The kubeconfig of the cluster whose Keycloak the stacks configure through a port-forward, when it is not the cluster that they
     * deploy, ie when they use the Keycloak of another project stack, which a project stack's config names for the TRE.  Optional: the cluster of the
     * stack when unset.
     */
    @PropertyInfo(value = "cluster of a Keycloak deployed elsewhere", report = false)
    KEYCLOAK_KUBECONFIG("KEYCLOAK_KUBECONFIG"),
    /**
     * The cloud of the cluster of {@link #KEYCLOAK_KUBECONFIG}, when the identity is on another cloud than the stacks that use it, eg a Data
     * Provider on Azure that uses an identity on AWS, so that the kubectl context that the port-forward needs is checked to be of that cloud, not the
     * stacks'.  Optional: the cloud of the stack when unset.
     */
    @PropertyInfo(value = "cloud of a Keycloak deployed elsewhere", report = false)
    KEYCLOAK_CLOUD("KEYCLOAK_CLOUD"),
    @PropertyInfo(value = "Keycloak admin user", secret = true)
    @RequiredBy({KEYCLOAK, POLARIS})
    KEYCLOAK_BOOTSTRAP_ADMIN_USERNAME("KEYCLOAK_BOOTSTRAP_ADMIN_USERNAME"),
    @PropertyInfo(value = "Keycloak admin password", secret = true)
    @RequiredBy({KEYCLOAK, POLARIS})
    KEYCLOAK_BOOTSTRAP_ADMIN_PASSWORD("KEYCLOAK_BOOTSTRAP_ADMIN_PASSWORD"),
    @PropertyInfo(value = "database vendor of Keycloak", secret = true)
    @RequiredBy(KEYCLOAK)
    KEYCLOAK_DB("KEYCLOAK_DB"),
    @PropertyInfo(value = "database URL of Keycloak", secret = true)
    @RequiredBy(KEYCLOAK)
    KEYCLOAK_DB_URL("KEYCLOAK_DB_URL"),
    @PropertyInfo(value = "database user of Keycloak", secret = true)
    @RequiredBy(KEYCLOAK)
    KEYCLOAK_DB_USERNAME("KEYCLOAK_DB_USERNAME"),
    @PropertyInfo(value = "database password of Keycloak", secret = true)
    @RequiredBy(KEYCLOAK)
    KEYCLOAK_DB_PASSWORD("KEYCLOAK_DB_PASSWORD"),
    /**
     * The SMTP server that the realm of the Keycloak sends its emails through, eg the invitations to the members of a project stack, which they set
     * their password and second factor by.  Optional: with no host, the realm sends none, and an invitation fails (it is a warning, as the
     * member is made all the same, but gets no email, and is not invited again by a later sync, only by {@code manage-identity invite}).  Set in the env of
     * the Keycloak, before the members are made.
     */
    @PropertyInfo(value = "SMTP server that sends the invitations", defaultTo = "no emails", usedBy = KEYCLOAK)
    KEYCLOAK_SMTP_HOST("KEYCLOAK_SMTP_HOST"),
    /** The port of {@link #KEYCLOAK_SMTP_HOST}.  Optional: 587 when empty, as for the usual STARTTLS submission. */
    @PropertyInfo(value = "SMTP port", defaultTo = "587", usedBy = KEYCLOAK)
    KEYCLOAK_SMTP_PORT("KEYCLOAK_SMTP_PORT"),
    /** The address that the emails of the realm are sent from.  Required with {@link #KEYCLOAK_SMTP_HOST}. */
    @PropertyInfo("sender of the emails")
    @RequiredBy(value = KEYCLOAK, whenSet = "KEYCLOAK_SMTP_HOST")
    KEYCLOAK_SMTP_FROM("KEYCLOAK_SMTP_FROM"),
    /** How the connection to the SMTP server is secured: {@code starttls}, {@code ssl} or {@code none}.  Optional: {@code starttls} when empty. */
    @PropertyInfo(value = "SMTP security: starttls, ssl or none", defaultTo = "starttls", usedBy = KEYCLOAK)
    KEYCLOAK_SMTP_SECURITY("KEYCLOAK_SMTP_SECURITY"),
    /** The user that authenticates to the SMTP server, in {@code secret.properties}.  Optional: none authenticates when empty. */
    @PropertyInfo(value = "SMTP user", defaultTo = "no authentication", secret = true, usedBy = KEYCLOAK)
    KEYCLOAK_SMTP_USERNAME("KEYCLOAK_SMTP_USERNAME"),
    /** The password of {@link #KEYCLOAK_SMTP_USERNAME}, in {@code secret.properties}. */
    @PropertyInfo(value = "SMTP password", secret = true, usedBy = KEYCLOAK)
    KEYCLOAK_SMTP_PASSWORD("KEYCLOAK_SMTP_PASSWORD"),

    // Guacamole
    @PropertyInfo(value = "Guacamole database host", secret = true)
    @RequiredBy(JUPYTER)
    GUACAMOLE_DB_HOST("GUACAMOLE_DB_HOST"),
    @PropertyInfo(value = "Guacamole database username", secret = true)
    @RequiredBy(JUPYTER)
    GUACAMOLE_DB_USERNAME("GUACAMOLE_DB_USERNAME"),
    @PropertyInfo(value = "Guacamole database password", secret = true)
    @RequiredBy(JUPYTER)
    GUACAMOLE_DB_PASSWORD("GUACAMOLE_DB_PASSWORD"),

    // Gitea (via GiteaConfig), whose metadata is kept in the Postgres database gitea_<cluster> at GITEA_DB_HOST
    @PropertyInfo(value = "Gitea database host", secret = true)
    @RequiredBy(GIT)
    GITEA_DB_HOST("GITEA_DB_HOST"),
    @PropertyInfo(value = "Gitea database username", secret = true)
    @RequiredBy(GIT)
    GITEA_DB_USERNAME("GITEA_DB_USERNAME"),
    @PropertyInfo(value = "Gitea database password", secret = true)
    @RequiredBy(GIT)
    GITEA_DB_PASSWORD("GITEA_DB_PASSWORD"),
    /** One of disable, require, verify-ca or verify-full.  Optional: {@code require} when unset. */
    @PropertyInfo(value = "SSL mode of the Gitea database", defaultTo = "require", secret = true, usedBy = GIT)
    GITEA_DB_SSL_MODE("GITEA_DB_SSL_MODE"),
    /** Size of the volume holding Gitea's git repositories, eg {@code 20Gi}.  Optional: {@code 10Gi} when unset. */
    @PropertyInfo(value = "size of the git repositories volume", defaultTo = "10Gi", secret = true, usedBy = GIT)
    GITEA_STORAGE_SIZE("GITEA_STORAGE_SIZE"),
    /**
     * How members reach and sign in to Gitea: {@code oidc}, {@code token} or {@code password}, see {@link GiteaAccess}.  Optional: {@code token}.
     */
    @PropertyInfo(value = "how members reach Gitea: oidc, token or password", usedBy = GIT, report = false)
    GITEA_ACCESS("GITEA_ACCESS"),
    @PropertyInfo(value = "Gitea admin user", secret = true)
    @RequiredBy(GIT)
    GITEA_ADMIN_USERNAME("GITEA_ADMIN_USERNAME"),
    @PropertyInfo(value = "Gitea admin password", secret = true)
    @RequiredBy(GIT)
    GITEA_ADMIN_PASSWORD("GITEA_ADMIN_PASSWORD"),

    // User that clients authenticate as, from users.csv
    @PropertyInfo(value = "user that clients authenticate as", secret = true)
    @RequiredBy(POLARIS)
    USER_ID("USER_ID"),

    // Polaris
    @PropertyInfo(value = "client id of the Polaris admin", secret = true)
    @RequiredBy(POLARIS)
    POLARIS_ID("POLARIS_ID"),
    @PropertyInfo(value = "client secret of the Polaris admin", secret = true)
    @RequiredBy(POLARIS)
    POLARIS_SECRET("POLARIS_SECRET"),
    @PropertyInfo("endpoint of Polaris")
    @RequiredBy(POLARIS)
    POLARIS_ENDPOINT("POLARIS_ENDPOINT"),
    /**
     * How the setup steps reach the REST API of Polaris: "port-forward" (the default) through a tunnel to its pod, which needs no
     * ingress access, or "https" through its public domain name, which its ingress may restrict.
     */
    @PropertyInfo(value = "how setup reaches Polaris: port-forward or https", defaultTo = "port-forward", usedBy = POLARIS)
    POLARIS_ACCESS("POLARIS_ACCESS"),
    /**
     * {@code true} to have the deploy bootstrap Polaris again, once: it drops and makes again a Polaris database that is not bootstrapped for the {@link #POLARIS_ID} of the deploy, which is what an
     * existing database is when its admin client changes, as a Polaris is bootstrapped once, with the client id of its {@code root}: it loses what the database holds (its
     * catalogs, roles and principals).  Optional: off when unset or not {@code true}.  A database that is bootstrapped for the id, as the one made again is, is left as it is,
     * so it may stay on; one made before the id was recorded counts as bootstrapped for another, so it is made again once.
     */
    @PropertyInfo(value = "drops and bootstraps the Polaris database again", defaultTo = "false", usedBy = POLARIS)
    POLARIS_DB_BOOTSTRAP("POLARIS_DB_BOOTSTRAP"),
    @PropertyInfo(value = "Polaris database host", secret = true)
    @RequiredBy(POLARIS)
    POLARIS_DB_HOST("POLARIS_DB_HOST"),
    @PropertyInfo(value = "Polaris database user", secret = true)
    @RequiredBy(POLARIS)
    POLARIS_DB_USERNAME("POLARIS_DB_USERNAME"),
    @PropertyInfo(value = "Polaris database password", secret = true)
    @RequiredBy(POLARIS)
    POLARIS_DB_PASSWORD("POLARIS_DB_PASSWORD"),
    @PropertyInfo(value = "Polaris namespace", defaultTo = "OpsDefaults", usedBy = POLARIS)
    POLARIS_NAMESPACE("POLARIS_NAMESPACE"),
    @PropertyInfo(value = "Polaris external namespace", defaultTo = "OpsDefaults", usedBy = POLARIS)
    POLARIS_NAMESPACE_EXTERNAL("POLARIS_NAMESPACE_EXTERNAL"),
    @PropertyInfo(value = "Polaris table name", defaultTo = "OpsDefaults", usedBy = POLARIS)
    POLARIS_TABLE_NAME("POLARIS_TABLE_NAME"),

    @PropertyInfo(value = "id of the browser client", secret = true)
    @RequiredBy(JUPYTER)
    OAUTH2_CLIENT_ID("OAUTH2_CLIENT_ID"),
    @PropertyInfo(value = "secret of the browser client", secret = true)
    @RequiredBy(JUPYTER)
    OAUTH2_CLIENT_SECRET("OAUTH2_CLIENT_SECRET"),
    /** The secret of the project stack's Git client, {@code OIDC_GIT_AUDIENCE}, which its Gitea signs members in with.  Set for a project stack. */
    @PropertyInfo(value = "secret of the Git client of a project", secret = true, report = false)
    OIDC_GIT_CLIENT_SECRET("OIDC_GIT_CLIENT_SECRET"),
    /**
     * What registering the Jupyter browser client does to the redirect URIs of a client that is already there: {@code replace} them with its own, or {@code merge} its own
     * into them.  {@code merge} is for clouds that share a KeyCloak realm, and so the client, eg those of a test env set up together: each keeps its Jupyter's callbacks,
     * and those of a cloud that is no longer deployed stay, see {@code purge-redirect-uris}.  Optional: {@code replace} when blank or unset.
     */
    @PropertyInfo(value = "replace or merge the redirect URIs", defaultTo = "replace", usedBy = JUPYTER)
    OIDC_REDIRECT_STRATEGY("OIDC_REDIRECT_STRATEGY"),
    /**
     * Whether a stack may be deployed when the certs of its domain names are not all cached, so that Let's Encrypt is asked for them, which it allows only so
     * often.  Optional: {@code false} when blank or unset, ie the deploy stops.
     */
    @PropertyInfo(value = "deploys even if certs are not cached", defaultTo = "false")
    CERTS_UNCACHED_ALLOWED("CERTS_UNCACHED_ALLOWED"),
    @PropertyInfo(value = "secret of JupyterHub cookies", secret = true)
    @RequiredBy(JUPYTER)
    OAUTH2_COOKIE_SECRET("OAUTH2_COOKIE_SECRET"),
    /** Shared secret for Pomerium (32 random bytes, base64). */
    @PropertyInfo(value = "Pomerium shared secret", secret = true)
    @RequiredBy(JUPYTER)
    POMERIUM_SHARED_SECRET("POMERIUM_SHARED_SECRET"),
    /** Cookie encryption secret for Pomerium (32 random bytes, base64). */
    @PropertyInfo(value = "Pomerium cookie secret", secret = true)
    @RequiredBy(JUPYTER)
    POMERIUM_COOKIE_SECRET("POMERIUM_COOKIE_SECRET"),

    // JUPYTER
    @PropertyInfo(value = "password of the notebook desktop", secret = true)
    @RequiredBy(JUPYTER)
    JUPYTER_VNC_PASSWORD("JUPYTER_VNC_PASSWORD"),

    // Snowflake
    @PropertyInfo("Snowflake JDBC URL")
    @RequiredBy(SNOWFLAKE)
    SNOWFLAKE_JDBC_URL("SNOWFLAKE_JDBC_URL"),
    @PropertyInfo(value = "Snowflake private key", secret = true)
    @RequiredBy(SNOWFLAKE)
    SNOWFLAKE_PRIVATE_KEY("SNOWFLAKE_PRIVATE_KEY"),

    // Spark Connect
    @PropertyInfo(value = "Spark Connect server", defaultTo = "sc://localhost:15002", usedBy = SPARK)
    SPARK_CONNECT_URL("SPARK_CONNECT_URL"),

    /** Deprecated: used as the common domains only if {@code whitelist.yaml} is missing, see {@code WhitelistConfig} . */
    @PropertyInfo(value = "deprecated: use whitelist.yaml", report = false)
    ALLOWED_DOMAINS_CSV("ALLOWED_DOMAINS_CSV"),
    /** The cloud of the stack hosting the TRE, one of aws|azure|gcp.  Defaults to aws. */
    @PropertyInfo(value = "cloud hosting the TRE", defaultTo = "aws")
    TRE_CLOUD("TRE_CLOUD"),

    // The workspace identity, labelled on the notebook pods for an auditor. Optional, each label stamped only when set
    @PropertyInfo(value = "label of the notebook pods for an auditor", defaultTo = "not labelled", usedBy = JUPYTER)
    AUDIT_AE_ID("AUDIT_AE_ID"),
    @PropertyInfo(value = "label of the notebook pods for an auditor", defaultTo = "not labelled", usedBy = JUPYTER)
    AUDIT_PROJECT_ID("AUDIT_PROJECT_ID"),
    @PropertyInfo(value = "label of the notebook pods for an auditor", defaultTo = "not labelled", usedBy = JUPYTER)
    AUDIT_COMMISSIONING_ORGANIZATION_ID("AUDIT_COMMISSIONING_ORGANIZATION_ID"),
    @PropertyInfo(value = "label of the notebook pods for an auditor", defaultTo = "not labelled", usedBy = JUPYTER)
    AUDIT_TRE_ID("AUDIT_TRE_ID"),
    ;

    private final String name;

    AfonProperty(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public String getValueFrom(Properties properties) {
        String value = properties.getProperty(name);
        if (value == null) {
            throw new IllegalArgumentException("Property " + name + " not found");
        }
        return value;
    }

    /**
     * As {@link #getValueFrom(Properties)} but falls back to {@code defaultValue} when the property is
     * absent, instead of throwing an {@link IllegalArgumentException}.
     * Use for optional properties that have a sensible default.
     */
    public String getValueFrom(Properties properties, String defaultValue) {
        return properties.getProperty(name, defaultValue);
    }

    /**
     * @return the cloud that the property is of, by its name, or empty if it is of none
     */
    public Optional<AfonCloud> cloud() {
        String prefix = name.startsWith("GOOGLE_") ? "GCP" : name.substring(0, Math.max(0, name.indexOf('_')));
        return Arrays.stream(AfonCloud.values()).filter(cloud -> cloud.name().equals(prefix)).findFirst();
    }

    /**
     * @return what the property is
     */
    public PropertyInfo info() {
        return field().getAnnotation(PropertyInfo.class);
    }

    /**
     * @return the components that require the property, and when; none if no component does, or every stack needs it, see {@link PropertyInfo#required()}
     */
    public List<RequiredBy> requiredBy() {
        return List.of(field().getAnnotationsByType(RequiredBy.class));
    }

    private Field field() {
        try {
            return AfonProperty.class.getField(name());
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Set<String> getAllNames() {
        return Arrays.stream(values()).map(AfonProperty::getName).collect(Collectors.toSet());
    }

    public String toString() {
        return name;
    }
}
