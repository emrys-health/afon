# Release Notes

## 1.0-beta-13

**Milestone:** [1.0-beta-13](https://github.com/emrys-health/afon/milestone/14)
**Due:** 2027-01-15

### Upgrade notes
- **Loki keeps its logs in a bucket of its own ([#509](https://github.com/emrys-health/afon/issues/509))**
  - Set `<CLOUD>_LOKI_BUCKET` in `afon-<cloud>.properties`, eg `${ENV_NAME}-afon-loki`: it is required by every stack with monitoring, and the deploy fails without it. Run `<cloud>-create` to make the bucket (or the Azure container), then redeploy.
  - Logs already shipped stay in the catalog bucket, under `<cluster-name>/`, where Loki no longer looks. Delete them there once you no longer need them.
- **The Keycloak and Polaris stacks are monitored ([#509](https://github.com/emrys-health/afon/issues/509))**
  - `<cloud>-keycloak` and `<cloud>-polaris`, so the identity and Data Provider project stacks too, now deploy Prometheus, Alertmanager, Grafana and Loki. A `stacks.yaml` of your own has to add `CrdCleanup` and `Monitoring` to them.
  - Those stacks now also need the credentials Loki writes with: `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY`, `GOOGLE_APPLICATION_CREDENTIALS`, or `AZURE_STORAGE_ACCOUNT` and `AZURE_CONNECTION_STRING`. Check with `config-validate -s <stack-id>`.
  - A project stack made before this needs `<CLOUD>_LOKI_BUCKET` in the env it is made from, then `configure` again.
  - Monitoring needs more room on the nodes: check the node pool of these stacks, and give them larger nodes if pods stay Pending.
- **The Keycloak stacks can pin their egress IP**
  - `<cloud>-keycloak` otherwise gets a new address with each cluster, which the database has to allow again. To keep one, make it with `<cloud>-egress-ip create <cloud>-keycloak`, set `<CLOUD>_KEYCLOAK_EGRESS_IP` in `afon-<cloud>.properties`, run `db-whitelist <cloud>`, then redeploy.
  - `<cloud>-egress-ip` no longer takes a name for the address, but a stack id: it derives the name, see [egress IP](docs/cluster.md#egress-ip-aws). An address made under a name of your own stays as it is, and in use, but `show` and `delete` no longer find it: use the cloud's console.
  - The address of `<CLOUD>_EGRESS_IP` is now named `afon-egress-ip-<CLUSTER_NAME>`, so that envs sharing a cloud account each have their own. One named `afon-egress-ip` is still found by the env whose `<CLOUD>_EGRESS_IP` is set to it.

## 1.0-beta-12

**Milestone:** [1.0-beta-12](https://github.com/emrys-health/afon/milestone/13)
**Due:** 2026-12-21

### Upgrade notes
- **JDK 21 replaces JDK 17 ([#429](https://github.com/emrys-health/afon/issues/429))**
  - Building and running Afon needs JDK 21: the Maven build refuses any other version, and `afon-cli.sh` and `afon-portal.sh start` stop unless the `java` on the PATH is version 21.
  - To install it, run `afon-cli-scripts.sh local-setup -c <cloud>`. Brew's `openjdk@21` is keg-only: set `JAVA_HOME` to `$(brew --prefix openjdk@21)` and put its `bin` dir first on the PATH. Check both with `local-versions`, as `java-home` and `java-path`.
  - In a source tree, build with `clean` the first time, as classes compiled for Java 17 are otherwise kept.
  - Pull the `afon-base`, `afon-cli` and `afon-desktop` images again, or rebuild your own from them. Provision self-hosted runners again with `scripts/ansible`.
- **Members get a Git token from the hub, not a Gitea sign-in ([#494](https://github.com/emrys-health/afon/issues/494))**
  - New `GITEA_ACCESS` in `afon.properties`: `token` (the default), `oidc` (a project only) or `password` (outside a project only: the `users.csv` passwords, as before). With `token` the hub makes each member a Gitea account and a token when their notebook starts, which git uses for `gitea-http:3000`; nothing is served outside the cluster, and a member has no Gitea web interface. Set `password` outside a project to keep what you have.
  - `oidc` serves Gitea at `https://git.<jupyter domain>`, behind the gate, and signs members in with the project's Git client, so a member can read from outside the TRE what they put in Git. For it: `project-secret <project> git`, then `configure` and `manage-identity create` again, and issue the certificate of the new domain (`<cloud>-issue-cert --stack`).
  - `stacks.git` and `GIT_DOMAIN_NAME` are gone: remove `stacks.git` from every `project.yaml`, or it is refused. Redeploy the hub and Gitea. Gitea takes no password in a project: an account that an existing Gitea made from `users.csv` keeps its repositories but not its password; delete any tokens it holds.
  - Build and push the Spark image with `scripts/docker/spark-connect/build.sh --push`, then pin it with `docker-image --pin spark`, or the old image is still pulled. Rebuild the `afon-desktop` image too.
  - A Spark Connect client of your own needs PySpark 4.1.
- **`config-validate` checks what a stack needs ([#282](https://github.com/emrys-health/afon/issues/282))**
  - It is now a Java command: run it with `afon-cli.sh` or `afon.sh`, no longer with `afon-cli-scripts.sh`. With `-s <stack-id>`, it fails on a mandatory property that the stack needs but is missing or blank. Without it, that is only a warning.
- **Each project's Polaris has an admin client of its own ([#409](https://github.com/emrys-health/afon/issues/409))**
  - In project mode, run `project-secret <project> polaris` for every project stack (Data Providers and TREs), then `configure` again: `POLARIS_ID` becomes `<project>-polaris-admin`, and `configure` stops without `secrets/polaris.secret`. A TRE also needs `manage-identity create` again, to make its client.
  - Polaris is bootstrapped once, so an existing Data Provider's database lacks the new principal: set `POLARIS_DB_BOOTSTRAP=true` for the deploy, which drops and makes again a database that is not bootstrapped for `POLARIS_ID` (one made before the id was recorded counts as not), and loses its catalogs, roles and principals. It does not recreate a database that is. Outside a project nothing changes.
- **`OIDC_REQUIRE_TRUST=true` refuses a stack that cannot check the audience and `acr` of its tokens ([#410](https://github.com/emrys-health/afon/issues/410))**
  - Off by default, as before: a stack that does not set `OIDC_AUDIENCE` and `OIDC_ACR` checks only that a token is of the realm.  With it on, `setup` fails for such a stack, so set both, or leave it off in a test env.
  - A project stack's gate (Pomerium) and JupyterHub now also require the project's audience and `acr` of a member's token.
- **`project-store` stores the config and state of a project stack too ([#488](https://github.com/emrys-health/afon/issues/488))**
  - A snapshot now holds the config secrets and tofu states, not just the definition and its client secrets: check who can read the `afon-projects` store.
- **The stack role `catalog` is renamed `data` ([#485](https://github.com/emrys-health/afon/issues/485))**
  - Use `data` in your own `stacks.yaml` and `stack-flows.yaml`, scripts and commands, eg `manage-stack setup <cloud>-data`.  `catalog` is still accepted, but is deprecated.
- **The smoke scripts take long options only ([#483](https://github.com/emrys-health/afon/issues/483))**
  - `smoke-test`, `smoke-notebook` and `smoke-signing` no longer take short options, as `afon-cli.sh` took some of them for its own: `-h` aside, use long options (as detailed by the `-h`).
- **Stricter KeyCloak ([#435](https://github.com/emrys-health/afon/issues/435))**
  - For non-project deployments:
    - all passwords in `$HOME/.afon/config/users.csv` and `POLARIS_SECRET` in `$HOME/.afon/config/secrets.properties` need to be 12 characters or more.
    - reset passwords must not be the same as the previous three. If they are, `setup` will not change the password and just log a `WARN`ing.

### Closed Issues (38)

- **security, devops** — [#505](https://github.com/emrys-health/afon/issues/505) Remove real users from the template users and unit tests
- **security, devops** — [#504](https://github.com/emrys-health/afon/issues/504) Ensure a failed image signature check is reported in console output
- **devops** — [#503](https://github.com/emrys-health/afon/issues/503) Share the common actions of the release workflows
- **devops, cli** — [#502](https://github.com/emrys-health/afon/issues/502) Bring up or take down a project stack with all the stacks it needs
- **devops, cli, portal** — [#501](https://github.com/emrys-health/afon/issues/501) Show the status of non-project stacks in the CLI and portal
- **security, configuration** — [#500](https://github.com/emrys-health/afon/issues/500) Configure the cluster admins of a stack
- **devops, configuration** — [#499](https://github.com/emrys-health/afon/issues/499) Command `<cloud>-update-kube-config` should check cluster access and honour --dry-run
- **security** — [#498](https://github.com/emrys-health/afon/issues/498) Delete Gitea tokens of a member when removed from a project
- **security, configuration** — [#497](https://github.com/emrys-health/afon/issues/497) Handover the user access fails
- **devops** — [#495](https://github.com/emrys-health/afon/issues/495) Polaris dependencies updates
- **security, configuration** — [#494](https://github.com/emrys-health/afon/issues/494) Allow members to reach Gitea with a token from the hub, or sign in with Keycloak
- **security, devops** — [#492](https://github.com/emrys-health/afon/issues/492) Pin the afon-desktop image to the release version
- **enhancement** — [#491](https://github.com/emrys-health/afon/issues/491) Polaris upgrade and table registry
- **configuration** — [#490](https://github.com/emrys-health/afon/issues/490) The Spark version of the deployed resources should be aligned with the `pom.xml`
- **security** — [#489](https://github.com/emrys-health/afon/issues/489) Unnecessary KeyCloak config for Polaris
- **configuration** — [#488](https://github.com/emrys-health/afon/issues/488) Allow handover of a project stack's config and state
- **api** — [#487](https://github.com/emrys-health/afon/issues/487) Ensure all `afon-cli.sh` commands handle help requests
- [#486](https://github.com/emrys-health/afon/issues/486) Portal: read-only web view of a deployer's project stacks
- **configuration, api** — [#485](https://github.com/emrys-health/afon/issues/485) Merge the stack and project stack roles, renaming `catalog` to `data`
- **configuration, project** — [#484](https://github.com/emrys-health/afon/issues/484) Project stack config repeats some properties
- **testing, api** — [#483](https://github.com/emrys-health/afon/issues/483) Smoke scripts should not use options that conflict with `afon-cli.sh`
- **configuration, api** — [#482](https://github.com/emrys-health/afon/issues/482) `afon-cli.sh` should pass its `--stack` option to the `<cloud>-issue-cert` commands it executes
- **devops** — [#481](https://github.com/emrys-health/afon/issues/481) Ensure that scripts started from Java use consistently the same source root
- [#480](https://github.com/emrys-health/afon/issues/480) Run acceptance tests only in container
- **security, configuration** — [#479](https://github.com/emrys-health/afon/issues/479) Add `diff` action to `config-vault`
- **devops** — [#478](https://github.com/emrys-health/afon/issues/478) Make the CLI release workflow safe to re-run
- **security** — [#437](https://github.com/emrys-health/afon/issues/437) Continuum: Spark Connect token verification omits audience, azp, acr and project claims, so any realm token is a valid session credential
- **devops, configuration** — [#429](https://github.com/emrys-health/afon/issues/429) Upgrade from JDK 17 to JDK 21
- **security** — [#410](https://github.com/emrys-health/afon/issues/410) The TRE's tools should check the audience, project claim and `acr` of a token
- **security, configuration** — [#409](https://github.com/emrys-health/afon/issues/409) Separate Polaris admin identities for Data Providers and TREs in project mode
- **security** — [#408](https://github.com/emrys-health/afon/issues/408) Security: if Polaris only uses one KeyCloak, this should be mandatory
- **devops, smoke test** — [#404](https://github.com/emrys-health/afon/issues/404) Ensure Spark Connect driver tolerates flaky node and fails fast when it is missing
- **bug** — [#384](https://github.com/emrys-health/afon/issues/384) `config-init -e` fails on a new machine, and leaves `~/.afon/cdktf` linked to a folder that doesn't exist
- **devops** — [#347](https://github.com/emrys-health/afon/issues/347) Ensure Polaris is ready before setup
- **devops** — [#344](https://github.com/emrys-health/afon/issues/344) Investigate why `aws-full` cluster ends up with broken pod networking
- **devops** — [#343](https://github.com/emrys-health/afon/issues/343) Ensure full stack `delete` fails fast when the cluster is unhealthy
- [#282](https://github.com/emrys-health/afon/issues/282) `config-validate` should check mandatory properties per stack and report missing optional ones
- **devops** — [#233](https://github.com/emrys-health/afon/issues/233) Prevent loss of tofu state when a deploy is interrupted

## 1.0-beta-11

**Milestone:** [1.0-beta-11](https://github.com/emrys-health/afon/milestone/12)
**Due:** 2026-12-10

### Upgrade notes

**IMPORTANT:** one-off steps when upgrading from 1.0-beta-10:

- **A stack deploy/setup stops when certificates are not cached ([#476](https://github.com/emrys-health/afon/issues/476)):**
  - `manage-stack deploy` and `setup` first check that the certificates of the stack's domains, including `auth.<Jupyter domain>`, are cached, where the env caches them (ACM on AWS, a Key Vault on Azure, Secret Manager on GCP with `GCP_SECRETS_ENABLED=true`).  Check with `afon-cli.sh <cloud>-issue-cert --check`, and issue those missing with `afon-cli.sh <cloud>-issue-cert`.
  - On Azure and GCP, to deploy without them, set `CERTS_UNCACHED_ALLOWED=true` in `afon.properties`: Let's Encrypt is then asked for them on each deploy, which it allows only 5 times a week for the same names.  On AWS the certificates must be in ACM, as the deploy looks them up there.
- **Users/Members are added and removed without redeploying ([#468](https://github.com/emrys-health/afon/issues/468)):**
  - Edit `users.csv`, or `project.yaml`, which stay authoritative, and run `manage-identity sync-members`: see [Members](docs/jupyter.md#members).
  - JupyterHub and the gateway admit the members of a Keycloak group.  Outside a project, the setup of a stack with Jupyter makes the group `afon-members` from `users.csv`.  For a project's TRE, run `manage-identity create` and `sync-members` **before** deploying it, or its members are refused.
  - Outside a project, `sync-members` also applies the data access in Polaris from `users-acl.csv`, as `configure-users <cloud> all` does, to the stacks that have Polaris: access granted by other means through the catalog roles that it manages is dropped.  For a project, each Data Provider runs `manage-data grant <project> <catalog>` again after the members change.
  - Users' desktops (VNC password, VNC Service and Guacamole connection) are now made when a user logs in and their notebook pod starts, not by the deploy.
- **Pomerium replaces oauth2-proxy as the gateway of JupyterHub and Guacamole ([#29](https://github.com/emrys-health/afon/issues/29)):**
  - Add `POMERIUM_SHARED_SECRET` and `POMERIUM_COOKIE_SECRET` to `secret.properties`, each 32 random bytes, base64-encoded, eg `openssl rand -base64 32`, generated separately.  The deploy fails without them.  `OAUTH2_CLIENT_ID`, `OAUTH2_CLIENT_SECRET` and `OAUTH2_COOKIE_SECRET` stay, as JupyterHub still uses them.  `OIDC_EMAIL_DOMAIN` is no longer read: `afon-cli.sh config-updates` removes it.  Project TREs need nothing, as their secrets are generated.
  - Pomerium serves the login at `auth.<Jupyter domain>`, in the Jupyter DNS zone, so no new zone or property is needed, but it needs a certificate: run `afon-cli.sh aws-issue-cert`, `afon-cli.sh azure-issue-cert acme` and `afon-cli.sh gcp-issue-cert acme` again, and check each with `--check`, eg `afon-cli.sh azure-issue-cert --check`: the certificates that exist are kept.  On AWS, issue it before the next deploy **or teardown** of a stack deployed earlier, including a project TRE (`afon-cli.sh manage-project-stack run <project> aws-issue-cert --stack aws-full`), as the plan looks the certificate up in ACM and fails with `reading ACM Certificates: empty result` without it.  Azure and GCP do not look certificates up, so there it is only needed to deploy.
  - Deploy the stacks that have Jupyter again, eg `afon-cli.sh manage-stack setup <cloud>-full --replace`: the setup registers the new redirect URIs of the browser client in Keycloak (`https://auth.<Jupyter domain>/oauth2/callback`, `https://auth.<Jupyter domain>/.pomerium/signed_out` and `https://<Jupyter domain>/hub/oauth_callback`).  For clouds that share a realm, set `OIDC_REDIRECT_STRATEGY=merge`, or each setup replaces the URIs of the others.  For a project's TRE, run `manage-identity create` again.
  - Pomerium (`pomerium/pomerium` v0.30.8, pinned by digest) is a new image.  If `<CLOUD>_IMAGE_REGISTRY` is set, copy and sign it before the deploy, or the pod stays in `ImagePullBackOff`: `afon-cli.sh docker-image --sign --cloud <cloud> pomerium`.  On AWS run `afon-cli.sh aws-signing create` first, which makes its ECR repository.  With no registry, nothing is needed.
- **`gcp-destroy` keeps the shared service accounts ([#454](https://github.com/emrys-health/afon/issues/454)):**
  - It no longer deletes `GCP_SERVICE_ACCOUNT` and `external-sa`, nor the HMAC key and the roles on the project that go with them, as every env of the project shares them.  To destroy the last env of a project, run `afon-cli.sh gcp-destroy --delete-service-accounts`.
  - The BigLake Iceberg REST catalog, its bucket and the BigLake service agent's role, which the acceptance tests use, are shared by the envs too, so they are made and destroyed by two commands of their own, which `gcp-create` and `gcp-destroy` run: `gcp-create-iceberg-endpoint` is renamed `gcp-create-biglake`, and also creates the catalog if there is none, and `gcp-destroy-biglake` deletes the catalog and the bucket.  `gcp-create` runs `gcp-create-biglake`, idempotent as it is; `gcp-destroy` runs `gcp-destroy-biglake` only with `--delete-service-accounts`, which also revokes the service agent's role on `GCP_SERVICE_ACCOUNT`.  Nothing needs doing when upgrading, but a script that runs `gcp-create-iceberg-endpoint` must run `gcp-create-biglake` instead.
- **`generate-cleanup-script` is replaced by `<cloud>-cluster-cleanup` ([#234](https://github.com/emrys-health/afon/issues/234)):**
  - Run `afon-cli.sh <cloud>-cluster-cleanup <stack-id>` instead: it deletes what a stack left in the cloud itself, in one run, rather than writing a script for the user to run, and refuses a stack whose tofu state has resources unless `--force` is given after the stack, in which case it moves the tofu state aside once done.  The Azure cleanup no longer deletes the resource group `AZURE_RESOURCE_GROUP`.

### Closed Issues (41)

- **devops, configuration** — [#477](https://github.com/emrys-health/afon/issues/477) Add project-store command to push and pull project configuration
- **security, configuration** — [#476](https://github.com/emrys-health/afon/issues/476) Stop a stack deploy/setup when certificates are not cached
- **bug** — [#472](https://github.com/emrys-health/afon/issues/472) Smoke tests are tied to AWS
- **devops** — [#471](https://github.com/emrys-health/afon/issues/471) Export the plan of a stack in HCL
- **security, configuration** — [#470](https://github.com/emrys-health/afon/issues/470) Allow more than one signer for `aws-signing create`
- **security, configuration** — [#469](https://github.com/emrys-health/afon/issues/469) Add a `kube-keycloak-admin` command to reset a user's OTP
- **security, configuration** — [#468](https://github.com/emrys-health/afon/issues/468) Add and remove users without redeploying the TRE
- **configuration, usability** — [#467](https://github.com/emrys-health/afon/issues/467) Add `emrys-afon` theme and make it the default
- **bug, devops** — [#466](https://github.com/emrys-health/afon/issues/466) Azure stack delete failing to uninstall Kyverno
- **usability** — [#465](https://github.com/emrys-health/afon/issues/465) Add desktop shortcuts to the notebook pod desktop
- **usability** — [#463](https://github.com/emrys-health/afon/issues/463) Add RStudio to the `afon-desktop` image
- **security, devops** — [#462](https://github.com/emrys-health/afon/issues/462) Docker image signing should fail if the signing key cannot be read
- **devops, configuration** — [#461](https://github.com/emrys-health/afon/issues/461) Migrate `afon-cdk` from CDKTF to CDKTN
- **configuration** — [#459](https://github.com/emrys-health/afon/issues/459) Normalise the GCP service account key when properties are loaded
- **devops, testing** — [#458](https://github.com/emrys-health/afon/issues/458) Run all the acceptance specs in the container workflow, on the same env as the smoke tests
- **devops** — [#455](https://github.com/emrys-health/afon/issues/455) Reduce Docker image publishing time
- **security, configuration** — [#454](https://github.com/emrys-health/afon/issues/454) Guard `gcp-destroy` against deleting the shared service accounts
- **security, configuration** — [#453](https://github.com/emrys-health/afon/issues/453) Improve handling of HMAC key in commands `gcp-create` and `gcp-destroy`
- **security** — [#452](https://github.com/emrys-health/afon/issues/452) Continuum: Kyverno's own images are deployed by mutable tag with no digest pin, signature or policy coverage
- **security** — [#450](https://github.com/emrys-health/afon/issues/450) Protect the AWS Gitea retained volume from deletion by hand
- **smoke test** — [#449](https://github.com/emrys-health/afon/issues/449) Keep the logs of crash-looping pods when a Helm release is rolled back during smoke test setup
- **security** — [#448](https://github.com/emrys-health/afon/issues/448) Continuum: Realm MFA hardening is only applied when a Jupyter domain is configured
- **security** — [#444](https://github.com/emrys-health/afon/issues/444) Continuum: Spark audit trail names the user from an unverified, client-supplied JWT claim
- **security** — [#443](https://github.com/emrys-health/afon/issues/443) Continuum: Trino coordinator accepts any realm-signed JWT
- **devops, api** — [#442](https://github.com/emrys-health/afon/issues/442) Add `gitea-status` command to show Gitea's volume and database
- **testing** — [#441](https://github.com/emrys-health/afon/issues/441) Allow the specs of a cloud to be skipped in the acceptance tests
- **api, project** — [#438](https://github.com/emrys-health/afon/issues/438) Project `manage-data`: drop a table, release every table of staging, stricter options
- **security** — [#431](https://github.com/emrys-health/afon/issues/431) Continuum: Spark Connect artifact allow-list matches raw name prefixes
- **testing** — [#430](https://github.com/emrys-health/afon/issues/430) Create multi-project synthetic data
- **security** — [#425](https://github.com/emrys-health/afon/issues/425) Continuum security check: allowed directories can be escaped with  the usage of '..'
- **security, configuration** — [#420](https://github.com/emrys-health/afon/issues/420) Make signing-registry aware of the mirrored Kyverno images
- **usability** — [#415](https://github.com/emrys-health/afon/issues/415) Python version mismatch between workers and driver in Spark
- **devops, smoke test** — [#405](https://github.com/emrys-health/afon/issues/405) Protect the Azure Gitea retained volume from accidental deletion
- [#403](https://github.com/emrys-health/afon/issues/403) Investigation: a choice of IDE images
- **devops, configuration** — [#345](https://github.com/emrys-health/afon/issues/345) Make AWS EKS NodePool configurable
- **devops** — [#338](https://github.com/emrys-health/afon/issues/338) Detect resources left in the cloud when a stack is deleted or deployed
- **enhancement** — [#303](https://github.com/emrys-health/afon/issues/303) Zero trust network architecture
- **devops, configuration** — [#245](https://github.com/emrys-health/afon/issues/245) Pin the config and cdktf env when running commands
- **devops** — [#237](https://github.com/emrys-health/afon/issues/237) Make AWS tofu-destroy more resilient in retrying resource deletes.
- **devops** — [#234](https://github.com/emrys-health/afon/issues/234) Replace the `generate-cleanup-script` command with `<cloud>-cluster-cleanup` commands
- **security, configuration** — [#29](https://github.com/emrys-health/afon/issues/29) Pomerium replaces oauth2-proxy as the gateway of JupyterHub and Guacamole 

## 1.0-beta-10

**Milestone:** [1.0-beta-10](https://github.com/emrys-health/afon/milestone/11)
**Due:** 2026-11-27

### Upgrade notes

**IMPORTANT:** one-off steps when upgrading from 1.0-beta-9:

- **The Jupyter browser client is registered by the stacks that deploy Jupyter ([#289](https://github.com/emrys-health/afon/issues/289)):**
  - The setup of a Polaris-only or KeyCloak-only stack no longer registers it: set up the stack that deploys Jupyter, or run `afon-cli.sh configure-users <cloud>`, which does both as before.  The setup now fails if the client cannot be created or updated, instead of using the old redirect URIs.
  - New optional `OIDC_REDIRECT_STRATEGY` (`afon.properties`): `replace` (the default) overwrites the redirect URIs of the client, as before; `merge` adds those of the Jupyter to them, so that clouds sharing a KeyCloak realm, eg in a test env, can all log in.  Leave it as `replace` in production.  `afon-cli.sh purge-redirect-uris <cloud> [--dry-run]` removes the ones that `merge` leaves behind for a cloud that is no longer deployed.
- **The Spark write of the table is no longer a setup step ([#406](https://github.com/emrys-health/afon/issues/406)):**
  - The table `admin.deployments` is now written by the smoke test `spark-polaris`: run it, eg `afon-cli.sh smoke-test <cloud> --tests spark-polaris`, before what reads the table (the smoke tests `trino` and `spark-connect`, and the notebook `stack-spark-connects.ipynb`, which fail without it).  The smoke notebooks are renamed in kebab-case.
- **`snapshot-stacks` and `compare-stacks` are replaced by `manage-stack` actions ([#426](https://github.com/emrys-health/afon/issues/426)):**
  - Use `afon-cli.sh manage-stack snapshot <dir> [<stack-id>...]` and `afon-cli.sh manage-stack compare <before-dir> <after-dir>` instead.
- **The Spark Connect URL must carry the user's token ([#414](https://github.com/emrys-health/afon/issues/414)):**
  - The server refuses (`UNAUTHENTICATED`) a client that does not send its OIDC token in the `x-afon-token` header: add `;x-afon-token=<token>` to the connection string, eg `sc://spark-connector-0-driver-svc:15002/;x-afon-token=<OIDC_TOKEN>`, in every notebook and script that connects to it.  The pod of a user who signs in to JupyterHub has it already in `SPARK_REMOTE`, which PySpark uses when the session is built with no `remote(...)`.  Deploy again to apply it.  See docs/architecture.md#spark-integration, which also lists what the server now refuses: JVM code of its clients, files on its local disks and tables in `spark_catalog`.
- **`signing-report` takes the cloud as an argument ([#335](https://github.com/emrys-health/afon/issues/335)):**
  - Add it to the commands you run: `afon-cli.sh signing-report <aws|azure|gcp> [<namespace>|all]`.
- **`docker-image --sign` needs `oras` binary ([#335](https://github.com/emrys-health/afon/issues/335)):**
  - Run `afon-cli.sh local-setup` to install it, or use the new `afon-cli` Docker image.
- **Cloud KMS signing of the Docker images ([#334](https://github.com/emrys-health/afon/issues/334), [#335](https://github.com/emrys-health/afon/issues/335), [#336](https://github.com/emrys-health/afon/issues/336)):**
  - Optional: set `<CLOUD>_IMAGE_REGISTRY` and `<CLOUD>_COSIGN_KEY` in `afon-<cloud>.properties` (suggested values are in the templates) to sign with a key of the cloud's KMS and keep the images in its registry, without a key file.  Then run `afon-cli.sh <cloud>-signing create`, `signing-public-key <cloud>` and `docker-image --sign --cloud <cloud>`, and deploy again.  See docs/stacks.md#image-signing.
  - On GCP, Workload Identity replaces the node service account for the pods if `GCP_WORKLOAD_IDENTITY=true`.
- **The Azure storage account requires TLS 1.2 ([#391](https://github.com/emrys-health/afon/issues/391)):**
  - Run `azure-create` again on a deployed env to apply it.  A client that only speaks TLS 1.0 or 1.1 can no longer connect.
- **The `pyspark-notebook` image is renamed `afon-desktop` in `docker-images.yaml` ([#407](https://github.com/emrys-health/afon/issues/407)):**
  - If you have a `docker-images.yaml` in `$AFON_HOME/config`, which replaces the shipped one, rename its entry `pyspark-notebook` to `afon-desktop`, or the deploy cannot find the desktop image of JupyterHub.

### Closed Issues (28)

- **devops, api** — [#426](https://github.com/emrys-health/afon/issues/426) Make manage-stack the command for all the actions on a stack in non-project mode
- **configuration, smoke test** — [#424](https://github.com/emrys-health/afon/issues/424) Run smoke tests as the project member, not as `USER_ID`
- **security, configuration** — [#421](https://github.com/emrys-health/afon/issues/421) Make the Kyverno image registry configurable
- **devops, testing** — [#419](https://github.com/emrys-health/afon/issues/419) Acceptance test improvements
- **devops** — [#418](https://github.com/emrys-health/afon/issues/418) Check database configuration before deleting or deploying stacks
- **devops, smoke test** — [#416](https://github.com/emrys-health/afon/issues/416) Run the smoke notebooks in a notebook pod, as a user does, in project and non-project mode
- **security, smoke test** — [#411](https://github.com/emrys-health/afon/issues/411) Add project TRE smoke members who can sign-in non-interactively
- **enhancement** — [#407](https://github.com/emrys-health/afon/issues/407) Rename docker image for desktop tools to afon-desktop
- **devops, smoke test** — [#406](https://github.com/emrys-health/afon/issues/406) Move the Spark write/read check from the stack setup to the smoke tests
- **usability** — [#402](https://github.com/emrys-health/afon/issues/402) VSCode as a potential IDE in the cluster
- **configuration, api** — [#401](https://github.com/emrys-health/afon/issues/401) Multi-project support in Afon
- **logging, devops, smoke test** — [#400](https://github.com/emrys-health/afon/issues/400) Store the logs of the cluster's pods in the logs store when a stack fails
- **devops, smoke test** — [#399](https://github.com/emrys-health/afon/issues/399) Smoke tests fail intermittently because the cluster cannot resolve a domain just deployed
- **security, devops** — [#398](https://github.com/emrys-health/afon/issues/398) Resolve Docker images against the cloud's image registry when defined
- **devops** — [#396](https://github.com/emrys-health/afon/issues/396) Clean up Maven release files after release.sh
- **security, smoke test** — [#395](https://github.com/emrys-health/afon/issues/395) Retry "pod can reach domain" checks in the network smoke test
- **enhancement, security** — [#391](https://github.com/emrys-health/afon/issues/391) Azure storage account requires TLS 1.2
- **bug** — [#390](https://github.com/emrys-health/afon/issues/390) Security advisories do not work / dead link
- [#389](https://github.com/emrys-health/afon/pull/389) fix: include transitive groups in query
- **bug** — [#388](https://github.com/emrys-health/afon/issues/388) bug: `rbac.sh` ignores roles inherited through Entra group membership
- **security** — [#387](https://github.com/emrys-health/afon/issues/387) Delete the entire KeyCloak database and run set up again
- **security** — [#386](https://github.com/emrys-health/afon/issues/386) Trino needs a client not a user to allow query
- **security, configuration** — [#336](https://github.com/emrys-health/afon/issues/336) GCP: Cloud KMS key and registry for Docker image signing
- **security, configuration** — [#335](https://github.com/emrys-health/afon/issues/335) Azure: Key Vault key and registry for Docker image signing
- **security, configuration** — [#334](https://github.com/emrys-health/afon/issues/334) AWS: KMS key and registry for Docker image signing
- **logging, security** — [#333](https://github.com/emrys-health/afon/issues/333) SmokeTest: try connecting to *_JUPYTER_DOMAIN_NAME with an incorrect password and check logs
- **usability** — [#328](https://github.com/emrys-health/afon/issues/328) Connect Jupyter to Trino and demonstrate it works
- **security, configuration** — [#289](https://github.com/emrys-health/afon/issues/289) Register the Jupyter browser client only for the stacks that contain Jupyter

## 1.0-beta-9

**Milestone:** [1.0-beta-9](https://github.com/emrys-health/afon/milestone/10)
**Due:** 2026-11-13

### Upgrade notes

**IMPORTANT:** one-off steps when upgrading from 1.0-beta-8:

- **The Spark cluster is replaced on the first deploy after upgrading:**
  - The name of the Spark cluster is now `SPARK_CLUSTER_NAME` (optional, `spark` when empty) and triggers the replacement of the Spark cluster and the Spark Connect server when it changes.  The default is `spark`, where the cluster was named `emrys`, so every deployed stack replaces its Spark cluster on the first deploy after upgrading, and Spark is unavailable for the minute or so that takes.  To keep `emrys`, set `SPARK_CLUSTER_NAME=emrys` in `afon.properties` before deploying; the cluster is still replaced once, as the triggers are new, but with the same name.
  - To rename the cluster, eg to `afon-spark`, set `SPARK_CLUSTER_NAME` in `afon.properties` and redeploy: the old cluster is deleted by the name it was created with, then the new one is created.  The Spark pods are then named `<name>-master-0` and `<name>-worker-*`.
- **`azure-create` and `gcp-create` no longer create DNS zones ([#346](https://github.com/emrys-health/afon/issues/346)):**
  - Run `afon-cli.sh dns-create-zones <aws|azure|gcp> <stack>` to create the DNS zone of each domain name the stack serves, the same way on every cloud.  On `azure`, run it after `azure-create`, which creates the resource group.  `gcp-create` no longer enables the Cloud DNS API either: `dns-create-zones gcp` does.
  - The zones that already exist are found by name and left as they are, so a deployed env needs no action, until it is created again.
- **Domain names may now be subdomains ([#346](https://github.com/emrys-health/afon/issues/346)):**
  - A `*_DOMAIN_NAME` can be a subdomain of a registered domain, eg `azure-polaris.emrys.click`, so one registered domain per env is enough.  Domain names as they are keep working, and can be mixed with subdomains.
  - `afon-cli.sh dns-delegate <aws|azure|gcp> <stack>` shows the `NS` records that delegate each domain name from its parent domain, for any DNS provider; with `--route53` it writes them to the Route 53 hosted zone of the parent domain, or, for a domain registered with Route 53 that has no such parent, replaces its registered nameservers, showing the old and the new.  See [DNS configuration](docs/dns_config.md).
  - Moving an env to subdomains: set the `*_DOMAIN_NAME` properties, run `dns-create-zones` and `dns-delegate`, check with `<cloud>-dns-zones`, then issue the certificates (`aws-issue-cert`) and deploy.
- **Gitea's database now has the cloud in its name:**
  - It is `gitea_<cloud>_<cluster>`, eg `gitea_aws_full_emrys_cluster`, no longer `gitea_<cluster>`, so that clusters of the same env on different clouds, which share the Postgres, do not share the records of their repositories.
  - A Gitea that is already deployed starts, when redeployed, with a new empty database: its users are created again from `users.csv`, but the records of its repositories are not, so the repositories on its volume are not listed.  To keep them, rename the database before redeploying: `ALTER DATABASE gitea_<cluster> RENAME TO gitea_<cloud>_<cluster>` (while Gitea is not running).
  - The database left behind by an earlier deployment whose volume is gone lists repositories with no files, for which Gitea answers `500`: drop it, or delete those repositories in Gitea.
- **Check `whitelist.yaml` when the domain names change ([#346](https://github.com/emrys-health/afon/issues/346)):**
  - The notebooks and Spark of a TRE can only resolve the names in `whitelist.yaml`, so one that lists the old domain names blocks the new ones: Spark and notebook pods fail with `UnknownHostException ... Temporary failure in name resolution`.
  - `afon-cli.sh config-updates` now writes the Polaris, Jupyter and OIDC domain names as the properties that hold them, eg `${AZURE_POLARIS_DOMAIN_NAME}`, so they follow the properties.  It never overwrites an existing `whitelist.yaml`: if yours was generated by an earlier version, replace those names by the properties, or start from the [template](templates/config/whitelist.yaml).
  - Redeploy the stack for a changed whitelist to take effect.
- **Polaris database user is now configurable ([#340](https://github.com/emrys-health/afon/issues/340)):**
  - It was hard coded; it is now the required property `POLARIS_DB_USERNAME` in `secret.properties`, next to `POLARIS_DB_PASSWORD`.
  - `afon-cli.sh config-updates` adds it, as `postgres` (the default of the template), before `POLARIS_DB_PASSWORD`: change it if the Polaris database uses another user, then run `config-validate`.
- **`github-secrets pull` is removed ([#378](https://github.com/emrys-health/afon/issues/378)):**
  - `afon-cli.sh github-secrets push` publishes the secrets only, no longer the encrypted copy of the config in the variable `AFON_CONFIG_BUNDLE`, and the `pull`, `--force` and `--no-bundle` options and the `AFON_SECRETS_PASSPHRASE` are gone.  To keep a copy of a config env and retrieve it, use `afon-cli.sh config-vault push|pull <tag> -c <cloud>`, which stores it in the secret store of a cloud.
- **The network and identity of an Azure stack have the cluster name in their names:**
  - They are now `<stack-type>-<CLUSTER_NAME>-aks-vnet`, `-aks-subnet`, `-aks-nsg` and `-aks-identity`, eg `full-emrys3-cluster-aks-identity`, no longer `full-aks-identity`, as on AWS and GCP, so that the envs that share a resource group can run side by side.
  - An Azure stack that is already deployed is replaced on its next deploy: delete it first, with `manage-stack delete <stack>`, so that the resources with the old names are removed.
- **Azure workload identity, as an alternative to the app secret ([#385](https://github.com/emrys-health/afon/issues/385)):**
  - New and optional, off by default, so no action is needed.  When the app registration of the env has a federated credential and no secret, set flag `AZURE_WORKLOAD_IDENTITY=true` in `secret-azure.properties` and leave `AZURE_APP_SECRET` blank.  Polaris then runs as an AKS workload identity and gets its token from the cluster.
  - The deployer needs the app registration role on the app, which an admin gives once with `afon-cli.sh azure-identity-admin grant [--deployer <deployer>]` (and takes back with `ungrant`), so that the build does not change hands.  Without it, the deploy fails fast after the cluster is created, saying why.  See [federated credential](docs/guides/azure/federated_credential.md).
- **KeyCloak is now IP whitelisted ([#377](https://github.com/emrys-health/afon/issues/377)):**
  - Only the public paths of KeyCloak are exposed, by the ALB (AWS) and Nginx (Azure, GCP); the admin paths are no longer reachable.  The new optional properties `AWS_KEYCLOAK_ALLOWED_CIDRS`, `AZURE_KEYCLOAK_ALLOWED_CIDRS` and `GCP_KEYCLOAK_ALLOWED_CIDRS` restrict who can reach those paths.  If omitted, KeyCloak is open to all, which `NetworkSmokeMain` flags in a prod-like env.
  - KeyCloak is now configured through a Kubernetes tunnel, so the deployer needs access to the cluster.

### Closed Issues (46)

- **documentation, api** — [#393](https://github.com/emrys-health/afon/issues/393) Cleanup scripts comment and help output
- **security, devops** — [#392](https://github.com/emrys-health/afon/issues/392) Make smoke tests robust against a late-starting OIDC server
- **security, configuration** — [#385](https://github.com/emrys-health/afon/issues/385) Support Azure workload identity
- **devops, configuration** — [#382](https://github.com/emrys-health/afon/issues/382) Make --cloud mandatory for config-vault and cdktf-store, and allow --cloud all for push
- **devops** — [#381](https://github.com/emrys-health/afon/issues/381) Qualify Azure network and identity resource names by cluster name to run envs side by side in one resource group
- [#379](https://github.com/emrys-health/afon/issues/379) KeyCloak exposes an `admin-cli` client_id by default. Remove.
- **security, devops, configuration** — [#378](https://github.com/emrys-health/afon/issues/378) Remove `github-secrets pull` and the AFON_CONFIG_BUNDLE variable
- **security, configuration** — [#377](https://github.com/emrys-health/afon/issues/377) IP whitelist KeyCloak
- **security, devops** — [#376](https://github.com/emrys-health/afon/issues/376) Check that the TLS certificates are available before the smoke tests deploy a stack
- **devops, api** — [#375](https://github.com/emrys-health/afon/issues/375) Make the Docker afon-base image build independent of GitHub's release downloads
- **devops, smoke test** — [#374](https://github.com/emrys-health/afon/issues/374) Add GitHub workflows to run the smoke tests per cloud in afon-cli container
- **security, smoke test** — [#373](https://github.com/emrys-health/afon/issues/373) Make the network smoke test check the allowed domains over HTTPS
- **devops, smoke test** — [#372](https://github.com/emrys-health/afon/issues/372) Raise KubeSpawner’s Kubernetes API timeouts so slow admission does not fail the spawn
- [#371](https://github.com/emrys-health/afon/issues/371) Allow concurrent stack deployments in Azure and GCP, as in AWS
- **devops** — [#370](https://github.com/emrys-health/afon/issues/370) Add automatic cdktf-store push/pull upon deploy/delete of stack
- **devops** — [#369](https://github.com/emrys-health/afon/issues/369) Add command tofu-init
- **security, devops, configuration** — [#368](https://github.com/emrys-health/afon/issues/368) Pin the Polaris images by digest to stop a perpetual plan diff on Kyverno clusters
- **devops** — [#367](https://github.com/emrys-health/afon/issues/367) Refuse to deploy an AWS stack when a VPC of the same name already exists
- **security** — [#366](https://github.com/emrys-health/afon/issues/366) Security: fix MFA can be bypassed with just a user's password
- **devops** — [#365](https://github.com/emrys-health/afon/issues/365) Add GitHub workflow to release `afon-cli` zip for both snapshot and tagged version
- [#364](https://github.com/emrys-health/afon/pull/364) Add Azure DevOps Agent image
- **devops, api** — [#362](https://github.com/emrys-health/afon/issues/362) Afon docker images:  split build from runtime and get version from pom
- **api** — [#361](https://github.com/emrys-health/afon/issues/361) Add `--debug` and `--lenient` flags for script execution
- **bug** — [#360](https://github.com/emrys-health/afon/issues/360) local-setup adds an apt repo that is already configured
- **api** — [#359](https://github.com/emrys-health/afon/issues/359) Ensure all scripts are run by bash
- **devops, configuration** — [#358](https://github.com/emrys-health/afon/issues/358) Added command `cdktf-store` to push and pull cdktf state and plans to cloud storage
- **security, configuration** — [#356](https://github.com/emrys-health/afon/issues/356) Extend command `config-vault` to support Azure and GCP
- **security, configuration** — [#355](https://github.com/emrys-health/afon/issues/355) AWS:  Add command to set up service user
- **security, configuration** — [#354](https://github.com/emrys-health/afon/issues/354) AWS: login, user setup and guide
- **configuration, tech debt** — [#353](https://github.com/emrys-health/afon/issues/353) Make Spark cluster name configurable
- **testing, smoke test** — [#352](https://github.com/emrys-health/afon/issues/352) Write smoke test results to `$AFON_HOME/smoke` and drop `--restrict-polaris`
- **devops** — [#351](https://github.com/emrys-health/afon/issues/351) Add maven-release workflow to publish Maven artifacts to GitHub Packages
- **security** — [#350](https://github.com/emrys-health/afon/issues/350) Fix desktop security vulnerability
- **logging, security** — [#348](https://github.com/emrys-health/afon/issues/348) Spark Logging of query and user
- **devops, configuration** — [#346](https://github.com/emrys-health/afon/issues/346) Use subdomains for the DNS names and manage DNS zones with `dns-*` commands
- **devops** — [#342](https://github.com/emrys-health/afon/issues/342) Add GCP full TRE stack
- **devops, configuration** — [#341](https://github.com/emrys-health/afon/pull/341) [#339] Refactor and enhance image building with CLI support
- **configuration** — [#340](https://github.com/emrys-health/afon/issues/340) Refactor DB settings
- **logging, security** — [#332](https://github.com/emrys-health/afon/issues/332) Trino: capture individual SQL statements
- **community** — [#325](https://github.com/emrys-health/afon/issues/325) Open-source renamed `afon` repo
- **logging, security** — [#323](https://github.com/emrys-health/afon/issues/323) Whitelisting is moving to YAML. Capture this as part of the deployment information
- **devops, configuration** — [#277](https://github.com/emrys-health/afon/issues/277) GCP Polaris logs to be persisted
- **security** — [#275](https://github.com/emrys-health/afon/issues/275) SmokeTest: check the Polaris database can only be connected from the cloud
- **security, api** — [#243](https://github.com/emrys-health/afon/issues/243) Check cloud login status when running manage-stack operations
- **security, devops, tech debt** — [#241](https://github.com/emrys-health/afon/issues/241) Prevent secrets being printed in clear in tofu's output and in afon log file
- **devops** — [#236](https://github.com/emrys-health/afon/issues/236) Tofu re-plan of a freshly deployed aws-full stack replaces two Services

## 1.0-beta-8

**Milestone:** [1.0-beta-8](https://github.com/emrys-health/afon/milestone/9)
**Due:** 2026-10-30

### Upgrade notes

**IMPORTANT:** one-off steps when upgrading from 1.0-beta-7:

- **AWS DNS zones and certificates looked up ([#314](https://github.com/emrys-health/afon/issues/314)):**
  - The properties in `AWS_*_{DNS_ZONES|CERT_ARN}` in `afon-aws.properties` are now ignored, so existing configs keep working;
  - `afon-cli.sh config-updates` removes them.
- **Check that each domain name has a hosted zone of its own name and an issued certificate before you deploy:**
  - `afon-cli.sh aws-issue-cert` issues the certificates, skips domain that already has one (`--force` requests a new one).
- **Optional KeyCloak domain name per cloud ([#317](https://github.com/emrys-health/afon/issues/317)):**
  - `AWS_`, `AZURE_` and `GCP_OIDC_DOMAIN_NAME`, blank by default, give a cloud a KeyCloak of its own; blank, the cloud uses `OIDC_DOMAIN_NAME`, so existing configs behave as before.
  - `OIDC_ISSUER_URL` is now a template: set it to `https://[OIDC_DOMAIN_NAME]/realms/polaris` so that it follows the domain name of the cloud.  An issuer with another host fails the stack synthesis.
  - `check-oidc` now takes the cloud: `afon-cli.sh check-oidc <cloud>`.
  - If a domain has several issued certificates, the latest is used.
- **TRE domain whitelist in `whitelist.yaml` ([#322](https://github.com/emrys-health/afon/issues/322)):**
  - `ALLOWED_DOMAINS_CSV` is deprecated: the domains are now listed per cloud in `whitelist.yaml` in the config dir (see [`whitelist.yaml`](templates/config/whitelist.yaml) and [configuration](docs/configuration.md)).
  - The file is not mandatory yet: without it `ALLOWED_DOMAINS_CSV` is still used, for every cloud, so existing configs keep working.
  - `afon-cli.sh config-updates` moves the domains of `ALLOWED_DOMAINS_CSV` to a new `whitelist.yaml`, organised by cloud: the Polaris, Jupyter and OIDC domain names of a cloud, and its storage endpoints (S3, Azure blob, `googleapis.com`), go in the section of that cloud, and any other name in `common`.  The same names are allowed, and the property is removed from `afon.properties` (its previous value is in the `.bak`).  It never overwrites an existing `whitelist.yaml`: then add the names by hand and remove the property.
  - If you use the GitHub workflows, publish the file with `afon-cli.sh github-secrets push`, which sets the `WHITELIST_YAML` secret.
- **`kind` and `cosign` for the acceptance tests ([#316](https://github.com/emrys-health/afon/issues/316)):**
  - The acceptance tests now include an image signing spec, which runs a [kind](https://kind.sigs.k8s.io) cluster in Docker and signs images with `cosign`, so **run `afon-cli.sh local-setup` to install `kind` and `cosign`** (pinned release binaries, like `kubectl` and `helm`, which it needs too).  Without them the spec fails, saying what is missing; leave it out with `-bp acceptance,-signing`.
  - On the self-hosted GitHub runners, run the ansible playbook again (`ansible-playbook runner-setup.yml`): its new `signing_tools` role installs them.
  - The acceptance tests are now chosen by profile, and all are run by default: `-bp acceptance,-signing` leaves the signing spec out, `-bp acceptance,signing` runs only it, and `-c <cloud>` (the profiles `aws`, `azure`, `gcp`) now runs only the access specs of that cloud, so **not the users spec any more**: add `-bp acceptance,users` for it.  See [acceptance tests](docs/acceptance_tests.md).
- **Kyverno audits the signatures of images in the `tre` stacks ([#316](https://github.com/emrys-health/afon/issues/316)):**
  - **Redeploying `aws-full` or `azure-full` installs Kyverno** (a `kyverno` namespace with its controllers, as a new Helm release), whatever your config.
  - It applies no policy until `AWS_COSIGN_PUBLIC_KEY` or `AZURE_COSIGN_PUBLIC_KEY` is set, and only logs a warning, so existing configs keep working: set it with `afon-cli.sh signing-public-key <aws|azure|gcp>`, which generates a throwaway key pair, or uses `<CLOUD>_COSIGN_KEY`, and writes the public key to `afon-<cloud>.properties`.  The new properties, all optional and blank by default, are in `templates/config`: copy the ones you need.
  - With the key, the `default` namespace is **audited**, never enforced: pods are admitted, and the images that are not signed with the key are recorded in the policy reports.  Read them with `afon-cli.sh signing-report`, and enforce a namespace, once its images are signed, with `<CLOUD>_IMAGE_POLICY_ENFORCED_NAMESPACES`.  Expect every image to be reported until the images are mirrored and signed with `afon-cli.sh docker-image --sign` (which needs cosign 3).
  - See [Kyverno](docs/stacks.md#verify-the-signatures-in-the-cluster) in the stacks documentation.
- **Azure deployer may be a service principal or a managed identity ([#324](https://github.com/emrys-health/afon/issues/324)):**
  - The cluster admin role assignment no longer fixes the principal type to `User`: Azure resolves it from the object id, so a pipeline can deploy as a service principal or a managed identity.  No config change is needed.
  - The deployer needs a role that can create role assignments (see [Azure roles](scripts/azure/roles.md)), and the identity deploying is now logged, eg `Deploying to Azure as servicePrincipal <app id>`.
- **`AZURE_AKS_NODE_POOL` separated by commas:** write `vmSize:Standard_D4s_v6,nodeCount:2`.  The old `;` separator is still read by the deploy, but the shell scripts that source `afon-azure.properties` take it as the end of a command (`nodeCount:2: command not found`), so an existing value with a `;` must be changed to `,` (or the `;` escaped as `\;`).

### Closed Issues (36)

- **bug** — [#337](https://github.com/emrys-health/afon/issues/337) Azure issue-cert: DNS access probe failed to clean up
- **devops** — [#331](https://github.com/emrys-health/afon/issues/331) Check deployed resources are deleted before deleting a stack tofu state
- **devops** — [#330](https://github.com/emrys-health/afon/issues/330) Add command `azure-rolling-upgrades` to show/cancel the rolling upgrades of an AKS cluster
- **usability** — [#329](https://github.com/emrys-health/afon/issues/329) Keep Gitea's repositories on a disk that outlives the cluster on Azure, as on AWS
- **bug** — [#324](https://github.com/emrys-health/afon/issues/324) bug: Azure Cluster Admin Princpal type is hardcoded as `User` - prevents `ServicePrincipal` / Pipeline based deployment
- **security, configuration** — [#322](https://github.com/emrys-health/afon/issues/322) Allow configuration of domain whitelisting via `whitelist.yaml`
- **logging, security, smoke test** — [#321](https://github.com/emrys-health/afon/issues/321) Smoke test: check commands executed on a Pod are captured by Tetragon and consumed by Loki
- **testing** — [#320](https://github.com/emrys-health/afon/issues/320) Move synthetic ehr generation to `scripts/data/synthetic-ehr.sh`
- [#319](https://github.com/emrys-health/afon/issues/319) Add 'unit' build profile
- **security, devops, api** — [#318](https://github.com/emrys-health/afon/issues/318) Move smoke test scripts under `scripts/smoke` so they run via the CLI
- **security, devops, configuration** — [#317](https://github.com/emrys-health/afon/issues/317) Support per-cloud OIDC domain names
- **security, configuration** — [#316](https://github.com/emrys-health/afon/issues/316) Docker Image signing and auditing
- **devops, configuration** — [#315](https://github.com/emrys-health/afon/issues/315) Add command to show the name servers of the cloud DNS zones, and whether the domains are delegated to them
- **security, configuration** — [#314](https://github.com/emrys-health/afon/issues/314) AWS DNS zones and certificates looked up from the domain name, not configured
- **bug** — [#313](https://github.com/emrys-health/afon/issues/313) IP whitelisting happens before setup for Polaris
- [#312](https://github.com/emrys-health/afon/issues/312) Allow Polaris access through a port-forward to its pod in the stack setup
- **security, configuration, api** — [#308](https://github.com/emrys-health/afon/issues/308) Add the `gcp-keycloak` stack
- **security, configuration** — [#307](https://github.com/emrys-health/afon/issues/307) Add whitelisting to GCP Polaris
- **security, devops, configuration** — [#306](https://github.com/emrys-health/afon/issues/306) Pin the egress IP on GCP
- **security, configuration** — [#305](https://github.com/emrys-health/afon/issues/305) Docker Image inventory, pinning and verification.
- **bug** — [#304](https://github.com/emrys-health/afon/issues/304) `config-init` does not create `catalogs.properties`, so a new env fails with "Unknown Afon catalog"
- **bug** — [#302](https://github.com/emrys-health/afon/issues/302) NetworkSmokeMain passes when it should fail if Polaris is unpatched
- **security, configuration** — [#301](https://github.com/emrys-health/afon/issues/301) Make `smoke/test.sh` check the Polaris https ingress by default
- **devops, configuration** — [#300](https://github.com/emrys-health/afon/issues/300) Pin the versions of the local setup tools and check them against the installed ones
- **documentation** — [#299](https://github.com/emrys-health/afon/issues/299) Add Azure guide docs
- **logging, security** — [#298](https://github.com/emrys-health/afon/issues/298) Deploy Tetragon
- **security, devops, configuration** — [#297](https://github.com/emrys-health/afon/issues/297) Pin the egress IP on Azure
- **configuration, tech debt** — [#296](https://github.com/emrys-health/afon/issues/296) Introduce AfonCloudProperty enum to replace String logical names in AfonPropertyProvider.getCloudValue()
- **enhancement** — [#295](https://github.com/emrys-health/afon/issues/295) Pass a single AfonUserProvider from the entry points instead of instantiating FileUserProvider in components
- **devops, community** — [#294](https://github.com/emrys-health/afon/issues/294) Add GitHub issue and pull request templates
- [#290](https://github.com/emrys-health/afon/issues/290) SmokeTest: make sure Git can be contacted from the Jupyter pod
- [#288](https://github.com/emrys-health/afon/issues/288) Write users to the same Iceberg table as config
- **security, configuration, api** — [#284](https://github.com/emrys-health/afon/issues/284) Deploy `aws-full` and `azure-full` together
- **testing** — [#201](https://github.com/emrys-health/afon/issues/201) Convert synthetic data from csv to parquet
- **configuration, tech debt** — [#135](https://github.com/emrys-health/afon/issues/135) Move trino config properties out of source control
- [#71](https://github.com/emrys-health/afon/issues/71) Trino security

## 1.0-beta-7

**Milestone:** [1.0-beta-7](https://github.com/emrys-health/afon/milestone/8)
**Due:** 2026-10-16

### Upgrade notes

**IMPORTANT:** one-off steps when upgrading from 1.0-beta-6:

- **Gitea in `tre` stacks ([#34](https://github.com/emrys-health/afon/issues/34)):** these stacks now deploy
  Gitea (the `Git` component), which needs `GITEA_*` properties that your existing config does not have, so **add them before you
  deploy or set the stack up again**, and rerun `afon-cli.sh aws-create tre` (or `azure-create tre`) to create the
  bucket.  The [issue #34](https://github.com/emrys-health/afon/issues/34) lists the properties, their defaults and which are optional, and the password rules (including the 8-character minimum for the passwords in `users.csv`).  `config-init` never overwrites an existing config dir, so copy them from `templates/config` and check what is missing with `afon-cli.sh config-validate`.  A missing required property fails the deploy before anything is created, naming the property.
- **GCP stacks named by type:** `gcp-keycloak` is new, and the GKE cluster, VPC, subnet and router of a GCP stack are now named
  `<stack-type>-<CLUSTER_NAME>`, as on AWS and Azure, so that the stacks run side by side.  **A `gcp-polaris` deployed by the previous
  version has them named `<CLUSTER_NAME>`, and deploying with this one replaces them: delete it first, with the previous version.**
  `gcp-create` now takes the stack, eg `gcp-create catalog`, and `gcp-issue-cert` issues the certs of every configured domain name.
- **New feature([#267](https://github.com/emrys-health/afon/issues/267)):** the stacks, and the flows run by `manage-stack run`, are now defined in `stacks.yaml` and `stack-flows.yaml`, bundled in the jar.  To define them differently, put a
  file of the same name in the config dir (`$AFON_HOME/config`), which replaces the bundled one entirely;
  `afon-cli.sh validate-stack --export-stacks` and `afon-cli.sh manage-stack run --export-flows` write a copy to start from.  A
  stack may have a `role` (`catalog`, `identity` or `tre`), which the flows and the checks find it by, so a `stacks.yaml` of your
  own needs a `role:` on the stacks they should find.  Wherever a stack is given, its id or its role works, eg
  `manage-stack setup aws-tre` or `afon-cli.sh aws-create tre`.  See [Define your own stacks](docs/stacks.md#define-your-own-stacks) and [Define your own flows](docs/stacks.md#define-your-own-flows).
- **Stack types replaced by ids or roles ([#292](https://github.com/emrys-health/afon/issues/292)):** the scripts that took
  a stack **type** (`keycloak`, `polaris`, `full`) now take the **stack id** or its **role** (`identity`, `catalog` or `tre`), so
  **replace the old argument in your own scripts and notes**:

  | before                                                           | now                                                                                     |
  |------------------------------------------------------------------|-----------------------------------------------------------------------------------------|
  | `afon-cli.sh manage-stack [delete/deploy/setup] <cloud>-full`    | `afon-cli.sh manage-stack [delete/deploy/setup] <cloud>-tre` (or `<cloud>-full`)        |
  | `afon-cli.sh manage-stack [delete/deploy/setup] <cloud>-polaris` | `afon-cli.sh manage-stack [delete/deploy/setup] <cloud>-catalog` (or `<cloud>-polaris`) |
  | `afon-cli.sh validate-stack <cloud>-full`                        | `afon-cli.sh validate-stack  <cloud>-tre` (or `<cloud>-full`)                           |
  | `afon-cli.sh <cloud>-cluster full`                               | `afon-cli.sh <cloud>-cluster tre` (or `<cloud>-full`)                                   |
  | `afon-cli.sh <cloud>-update-kube-config full`                    | `afon-cli.sh <cloud>-update-kube-config tre` (or `<cloud>-full`)                        |

  where `<cloud>=aws|azure`.  The stack ids, plan dirs, tofu state and resource names are **unchanged**, so existing
  deployments carry on.  `aws-keycloak` and `aws-polaris` (the status commands, without a stack) now find the running stack
  among the stacks that deploy Keycloak or Polaris in `stacks.yaml`.
- **`aws-create` and `azure-create` work out what to create from `stacks.yaml` ([#267](https://github.com/emrys-health/afon/issues/267)):**
  they resolve the stack by its id or its role, and create what the stack needs as `stacks.yaml` defines it: the DNS zone of each
  domain that its components hold, and the Gitea bucket or container if it deploys Git
  ([#34](https://github.com/emrys-health/afon/issues/34)).  Before, they replicated they logic based on the stack id.  No change for the
  bundled stacks.  A stack of your own with `Git` needs `AWS_GITEA_BUCKET` or `AZURE_GITEA_BUCKET` set too, as `*-full` does. Eg:

  | command | stack id | role |
  |---|---|---|
  | `afon-cli.sh aws-create <stack>` | `aws-full` | `tre` |
  | `afon-cli.sh azure-create [true\|false] <stack>` | `azure-polaris` | `catalog` |

### Closed Issues (31)

- **configuration, api** — [#292](https://github.com/emrys-health/afon/issues/292) Resolve a stack by id or by role
- [#291](https://github.com/emrys-health/afon/issues/291) Create/login scripts: mandatory stack id, Gitea and Polaris-log buckets, login selects the account
- **security, devops, configuration** — [#283](https://github.com/emrys-health/afon/issues/283) Support whitelisting in Azure
- **devops** — [#278](https://github.com/emrys-health/afon/issues/278) Check plan determinism in command `validate-stack`
- **logging** — [#276](https://github.com/emrys-health/afon/issues/276) Azure Polaris logs to be persisted
- **devops, configuration** — [#273](https://github.com/emrys-health/afon/issues/273) Support `azure-full` and `azure-keycloak` stacks
- **devops** — [#272](https://github.com/emrys-health/afon/issues/272) Shorter readable names for composite setup steps
- [#271](https://github.com/emrys-health/afon/issues/271) Provide per-command help docs
- [#270](https://github.com/emrys-health/afon/issues/270) Replace the golden-plan test with on-demand snapshot-stacks / compare-stacks
- **configuration, api** — [#269](https://github.com/emrys-health/afon/issues/269) Stack flows: a builder pattern for stack commands
- **devops, configuration, api** — [#267](https://github.com/emrys-health/afon/issues/267) Define stacks and flows at runtime in YAML files
- **configuration, api** — [#266](https://github.com/emrys-health/afon/issues/266) Drop the legacy per-stack ops commands and `StackStepsFactory`
- **logging** — [#265](https://github.com/emrys-health/afon/issues/265) AWS Polaris logs to be persistant
- **security, devops** — [#264](https://github.com/emrys-health/afon/issues/264) Authenticate GCP with Application Default Credentials
- [#263](https://github.com/emrys-health/afon/issues/263) Rename local setup scripts to `local/` directory
- **security** — [#262](https://github.com/emrys-health/afon/issues/262) Annotate the `polaris-tls` cert upon restore so cert-manager keeps the cached cert (GCP and Azure)
- **security, configuration** — [#261](https://github.com/emrys-health/afon/issues/261) Support storing TLS certificates from CA in GCP
- [#255](https://github.com/emrys-health/afon/issues/255) Rogue character in Polaris env var
- [#252](https://github.com/emrys-health/afon/issues/252) Unquoted secrets - can't handle metacharacters
- [#250](https://github.com/emrys-health/afon/issues/250) ALB health checks had never passed on any of the three ingresses
- [#249](https://github.com/emrys-health/afon/issues/249) Non-deterministic Terraform.
- **devops** — [#247](https://github.com/emrys-health/afon/issues/247) Add GitHub notifications to Slack channel `afon-ci` in case of failures
- **devops** — [#246](https://github.com/emrys-health/afon/issues/246) Cleanup spurious error messages during Maven release
- **configuration** — [#244](https://github.com/emrys-health/afon/issues/244) Make GCP_PROJECT_ID configurable
- **documentation** — [#242](https://github.com/emrys-health/afon/issues/242) Add contributing guidelines for Afon as an open-source project
- **security, tech debt** — [#239](https://github.com/emrys-health/afon/issues/239) Cleanup Polaris catalog and principal role setup, to avoid expected 404/409 WARNs
- **configuration, api, tech debt** — [#181](https://github.com/emrys-health/afon/issues/181) Compose stacks from cloud-agnostic components
- **configuration** — [#138](https://github.com/emrys-health/afon/issues/138) Remove Azure OAuth2 properties as obsolete
- **devops, testing** — [#116](https://github.com/emrys-health/afon/issues/116) Create smoke test suite for regression testing against a deployed cluster
- [#50](https://github.com/emrys-health/afon/issues/50) Hosted docs
- [#34](https://github.com/emrys-health/afon/issues/34) Add Git component for researchers

## 1.0-beta-6

**Milestone:** [1.0-beta-6](https://github.com/emrys-health/afon/milestone/6)
**Due:** 2026-09-30

### Upgrade notes

**IMPORTANT:** one-off steps when upgrading from 1.0-beta-5:

- **User config ([#231](https://github.com/emrys-health/afon/issues/231)):** run once, in each config env:
  ```shell
  afon-cli.sh config-user
  ```
  It updates the user config, renaming `USER_POLARIS_ID` to `USER_ID`, and drops `USER_POLARIS_SECRET` and
  `USER_POLARIS_EMAIL`, which are now looked up from `users.csv`.  It can then be rerun any time to show the configured
  user.
- **Per-stack state ([#232](https://github.com/emrys-health/afon/issues/232)):** stacks are now deployed per stack
  id, each with its own plan and tofu state, e.g. `stacks/aws-keycloak` and `terraform.aws-keycloak.tfstate`, rather
  than per cloud.  A stack deployed with 1.0-beta-5 or earlier is the *legacy stack* of its cloud, so the first `deploy`
  or `setup` in each cloud, and each cdktf env, stops and asks to delete it: rerun with `--replace`, or run
  `manage-stack delete <stack-id>` first.  See
  [upgrading to per-stack state](docs/stacks.md#upgrading-to-per-stack-state-one-off).
- **AWS resource names ([#232](https://github.com/emrys-health/afon/issues/232)):** AWS resources are now named
  from `<stack-type>-<CLUSTER_NAME>`, e.g. `keycloak-emrys-cluster`, so the first deploy recreates them.  The AWS
  scripts acting on a stack now take its type, e.g. `afon-cli.sh aws-cluster keycloak`.
- **Conflicting stacks ([#238](https://github.com/emrys-health/afon/issues/238)):** `deploy` and `setup` no longer
  delete other running stacks they conflict with, unless given `--replace`, and `delete <stack-id>` deletes just that
  stack (`delete aws-all` deletes every AWS stack).  `aws-keycloak` and `aws-polaris` can run side by side, as can
  `aws-full` with `AWS_KEYCLOAK_EXTERNAL=true` (a new, optional property in `afon-aws.properties`).  Some step names
  changed, e.g. `delete_stacks_conflicting_with_<stack-id>` and `deploy_complete_for_<stack-id>`, so check them before
  resuming a run from a step.

### Closed Issues (31)

- [#240](https://github.com/emrys-health/afon/issues/240) Add config-vault command to store/retrieve config by env and tag
- [#238](https://github.com/emrys-health/afon/issues/238) Handle conflicts while deploying an AWS stack
- **enhancement, devops** — [#235](https://github.com/emrys-health/afon/issues/235) Add `manage-stack` command to manage all stack operations
- **devops, configuration** — [#232](https://github.com/emrys-health/afon/issues/232) Allow multiple stack types to coexist in the same AWS cloud
- **configuration** — [#231](https://github.com/emrys-health/afon/issues/231) Replace USER_POLARIS_SECRET/EMAIL with lookup via AfonUserProvider.  Rename USER_POLARIS_ID to USER_ID.
- **devops** — [#230](https://github.com/emrys-health/afon/issues/230) Add AWS Keycloak-only stack
- **enhancement, tech debt** — [#229](https://github.com/emrys-health/afon/issues/229) Add afon-rest module
- **devops** — [#228](https://github.com/emrys-health/afon/issues/228) Ensure flag options override the corresponding env options in afon.sh and afon-cli.sh
- **security, tech debt** — [#227](https://github.com/emrys-health/afon/issues/227) Ensure all OIDC tokens are retrieved via IdentityProvider
- **devops, configuration** — [#226](https://github.com/emrys-health/afon/issues/226) Allow catalog exclusions in the user ACL
- **security** — [#225](https://github.com/emrys-health/afon/issues/225) Give each Polaris user their own principal role
- **devops** — [#224](https://github.com/emrys-health/afon/issues/224) Ensure <cloud>-polaris commands are aligned
- **devops, tech debt** — [#223](https://github.com/emrys-health/afon/issues/223) Suppress runtime JVM warnings
- **documentation** — [#221](https://github.com/emrys-health/afon/issues/221) Update docs to be command-centric
- **enhancement, devops** — [#220](https://github.com/emrys-health/afon/issues/220) Add timings for tofu operations and make tofu output stream configurable.
- **enhancement, devops** — [#219](https://github.com/emrys-health/afon/issues/219) Update release notes with issues closed for milestone version upon release
- **enhancement** — [#217](https://github.com/emrys-health/afon/issues/217) Guacamole should use different db name for different clusters
- **enhancement, configuration** — [#214](https://github.com/emrys-health/afon/issues/214) Add Afon theme UI branding for Guacamole and Keycloak
- **devops, configuration** — [#212](https://github.com/emrys-health/afon/issues/212) Make github/secrets.sh env-aware
- **devops** — [#208](https://github.com/emrys-health/afon/issues/208) Improve cleanupCRDs strategies in AWS Stacks
- [#202](https://github.com/emrys-health/afon/issues/202) Create test data in the cloud for demos
- **logging, security, smoke test** — [#199](https://github.com/emrys-health/afon/issues/199) PolarisRestClient fails silently upon auth failure
- [#198](https://github.com/emrys-health/afon/issues/198) Fix circular dependency between OIDC setup, catalog creation, and Polaris user config on a new Keycloak db
- [#195](https://github.com/emrys-health/afon/issues/195) Write deployment metadata to an Iceberg table
- **devops, configuration** — [#192](https://github.com/emrys-health/afon/issues/192) Centralise all docker image names
- **security, smoke test** — [#185](https://github.com/emrys-health/afon/issues/185) SmokeTest: data exfiltration
- **security** — [#177](https://github.com/emrys-health/afon/issues/177) Remove guacadmin from Guacamole's DB
- **security** — [#162](https://github.com/emrys-health/afon/issues/162) Key exfiltration danger
- **configuration, tech debt** — [#159](https://github.com/emrys-health/afon/issues/159) Deployment to a given cloud stack should only require properties for that cloud provider
- **security, configuration** — [#86](https://github.com/emrys-health/afon/issues/86) Remove all the Spark Connect pre-configured warehouses
- **devops** — [#84](https://github.com/emrys-health/afon/issues/84) AWS hangs on tofu destroy

## 1.0-beta-5

**Milestone:** [1.0-beta-5](https://github.com/emrys-health/afon/milestone/5)
**Due:** 2026-09-23

### Closed Issues (6)

- **devops, tech debt** — [#211](https://github.com/emrys-health/afon/issues/211) Drop afon-samples module
- **enhancement** — [#210](https://github.com/emrys-health/afon/issues/210) Keycloak hostname doesn't resolve inside the cluster for ~10 minutes
- **devops** — [#209](https://github.com/emrys-health/afon/issues/209) Add command name shorthands for ops exec *Main classes in afon.sh
- **devops** — [#200](https://github.com/emrys-health/afon/issues/200) AWS tofu destroy is unable to uninstall Helm release kube-prometheus-stack
- **security, devops** — [#197](https://github.com/emrys-health/afon/issues/197) Check AWS certs are issued when deploying new stack
- **devops, testing, configuration** — [#194](https://github.com/emrys-health/afon/issues/194) Runtime configuration of Polaris catalogs available via AfonCatalogs

## 1.0-beta-4

**Milestone:** [1.0-beta-4](https://github.com/emrys-health/afon/milestone/4)
**Due:** 2026-09-21

### Closed Issues (5)

- **configuration** — [#206](https://github.com/emrys-health/afon/issues/206) Make GCP_USER_ACCOUNT configurable
- **devops** — [#205](https://github.com/emrys-health/afon/issues/205) Add action shorthands for all script executions in afon.sh
- **devops, configuration** — [#203](https://github.com/emrys-health/afon/issues/203) Support script execution in afon-cli
- **configuration** — [#196](https://github.com/emrys-health/afon/issues/196) Allow configuration of OIDC users independently of Jupyter domain
- **devops, configuration** — [#193](https://github.com/emrys-health/afon/issues/193) Replace Maven AWS bundle artifact with explicit artifact dependencies

## 1.0-beta-3

**Milestone:** [1.0-beta-3](https://github.com/emrys-health/afon/milestone/1)
**Due:** 2026-09-11

### Closed Issues (3)

- **devops** — [#190](https://github.com/emrys-health/afon/issues/190) Add release notes to binary distributions
- **devops, configuration** — [#189](https://github.com/emrys-health/afon/issues/189) No HelmProvider registered in AwsPolarisStack
- **devops, configuration** — [#188](https://github.com/emrys-health/afon/issues/188) Make Polaris namespace and table names configurable

## 1.0-beta-2

**Milestone:** [1.0-beta-2](https://github.com/emrys-health/afon/milestone/2)
**Due:** 2026-09-10

### Closed Issues (18)

- **devops,tech debt** — [#187](https://github.com/emrys-health/afon/issues/187) Refactor the ops entry points for Polaris catalogs and users to look up Polaris and Jupyter domain names from config
- **configuration,tech debt** — [#180](https://github.com/emrys-health/afon/issues/180) Remove module afon-cluster
- **configuration,tech debt** — [#179](https://github.com/emrys-health/afon/issues/179) Make AcceptanceTestConfig cloud-aware
- **configuration** — [#176](https://github.com/emrys-health/afon/issues/176) Allow config templates to provide meaningful default values
- **enhancement,configuration** — [#175](https://github.com/emrys-health/afon/issues/175) Add AfonProperty ENV_NAME
- **enhancement,configuration** — [#174](https://github.com/emrys-health/afon/issues/174) Add AfonProperty GCP_REGION.  Move Defaults constants to CdkHelper.
- **enhancement,configuration** — [#173](https://github.com/emrys-health/afon/issues/173) Support interpolation of config property values
- **security,tech debt** — [#171](https://github.com/emrys-health/afon/issues/171) Apply DNS white listing to both the Jupyter pods and Spark pods
- **enhancement,configuration** — [#170](https://github.com/emrys-health/afon/issues/170) Ensure Polaris db name unique for each Polaris domain name and the schema and root principal are created
- **enhancement,question,security,tech debt** — [#169](https://github.com/emrys-health/afon/issues/169) Upgrade to AKS Kubernetes Node VM Standard_D2s_v6
- **configuration,tech debt** — [#167](https://github.com/emrys-health/afon/issues/167) Add DefaultPropertyProvider to lookup default values if any are missing in the file properties
- **enhancement** — [#166](https://github.com/emrys-health/afon/issues/166) Add IdentityProvider interface with KeyCloak-based implementation
- **configuration,tech debt** — [#165](https://github.com/emrys-health/afon/issues/165) Make Polaris catalog names configurable at runtime
- **configuration,tech debt** — [#164](https://github.com/emrys-health/afon/issues/164) Streamline catalog configuration and management
- **configuration** — [#163](https://github.com/emrys-health/afon/issues/163) Allow AfonPropertyProvider to override or set properties
- **configuration** — [#144](https://github.com/emrys-health/afon/issues/144) Separate the Azure commands in the create/destroy env scripts that need to be run by local admin
- **configuration,tech debt** — [#132](https://github.com/emrys-health/afon/issues/132) Rename properties for consistency
- [#62](https://github.com/emrys-health/afon/issues/62) Support storing of TLS certificate from CA

## 1.0-beta-1

**Milestone:** [1.0-beta-1](https://github.com/emrys-health/afon/milestone/3)
**Due:** 2026-08-27

### Closed Issues (107)

- **devops** — [#161](https://github.com/emrys-health/afon/issues/161) Provide versioned Maven releases
- **devops** — [#160](https://github.com/emrys-health/afon/issues/160) Make cdktf.out and terraform.tfstate locations configurable
- [#158](https://github.com/emrys-health/afon/issues/158) Make cloud create/destroy scripts idempotent
- [#157](https://github.com/emrys-health/afon/issues/157) Make deployment resilient to network errors
- [#156](https://github.com/emrys-health/afon/issues/156) Security Demo story
- **security** — [#154](https://github.com/emrys-health/afon/issues/154) Support configuration of catalogs each user is authorised for
- **security** — [#151](https://github.com/emrys-health/afon/issues/151) Multi-factor authentication enabled for all users.
- **security** — [#150](https://github.com/emrys-health/afon/issues/150) Security: Add MFA to KeyCloak
- **security** — [#149](https://github.com/emrys-health/afon/issues/149) Access restricted to the data a user needs for their work.
- **devops** — [#148](https://github.com/emrys-health/afon/issues/148) Support Polaris stack deploy and delete for all 3 cloud providers
- **security** — [#147](https://github.com/emrys-health/afon/issues/147) Security: lock down access to other pods from the spawned Jupyter pod
- **documentation** — [#146](https://github.com/emrys-health/afon/issues/146) Provide tech spec for partner organisations
- **devops** — [#143](https://github.com/emrys-health/afon/issues/143) Provide Afon CLI standalone executable
- **devops** — [#142](https://github.com/emrys-health/afon/issues/142) Separate population of Polaris catalogs from deployment of full stack
- **devops** — [#141](https://github.com/emrys-health/afon/issues/141) Setup GitHub workflow to deploy AWS stack on Linux
- **logging** — [#140](https://github.com/emrys-health/afon/issues/140) Activate console logging based on a JVM property
- **enhancement** — [#139](https://github.com/emrys-health/afon/issues/139) Rename KeyCloak security classes
- **enhancement** — [#134](https://github.com/emrys-health/afon/issues/134) Extract AfonCloud enum from AfonProperties
- [#130](https://github.com/emrys-health/afon/issues/130) Extract AfonPropertyProvider interface and AfonProperty enum
- **enhancement** — [#128](https://github.com/emrys-health/afon/issues/128) Replace redacted secret with the <property-key> in generated docs
- **enhancement** — [#127](https://github.com/emrys-health/afon/issues/127) The StepRunner should log the individual step in which the run failed
- **configuration** — [#126](https://github.com/emrys-health/afon/issues/126) Rename secret properties config files
- **configuration** — [#125](https://github.com/emrys-health/afon/issues/125) Move all config properties out of source control
- **devops,configuration** — [#124](https://github.com/emrys-health/afon/issues/124) Support multiple envs for building, runtime and deployment
- **documentation** — [#120](https://github.com/emrys-health/afon/issues/120) Reorganise documentation from READMEs to named docs.
- **enhancement** — [#119](https://github.com/emrys-health/afon/issues/119) Refactor ClusterClient to declare a factory method buildClient() for its subclasses
- **security** — [#118](https://github.com/emrys-health/afon/issues/118) Connectivity from a spawned Jupyter pod has full internet access
- **bug,tech debt** — [#117](https://github.com/emrys-health/afon/issues/117) Bug: OnboardAllUsersMain configures a cloud for users at the expense of other clouds
- **configuration** — [#115](https://github.com/emrys-health/afon/issues/115) Support user configuration from csv file
- **bug** — [#114](https://github.com/emrys-health/afon/issues/114) Azure build: West Mids provides the Resource Group whereas our code creates it
- **documentation,monitoring** — [#113](https://github.com/emrys-health/afon/issues/113) Support cluster monitoring from local env
- **logging** — [#111](https://github.com/emrys-health/afon/issues/111) Configure and manage jvm logging strategies
- **documentation** — [#104](https://github.com/emrys-health/afon/issues/104) Re-generate the documentation on each build
- **enhancement** — [#103](https://github.com/emrys-health/afon/issues/103) Add afon-ops execution entry point
- **configuration** — [#102](https://github.com/emrys-health/afon/issues/102) Support cloud-specific configuration properties
- **testing** — [#101](https://github.com/emrys-health/afon/issues/101) Allow tag-based execution of acceptance tests
- **devops** — [#99](https://github.com/emrys-health/afon/issues/99) Improve Maven build
- **devops** — [#98](https://github.com/emrys-health/afon/issues/98) Add profiles to Maven build
- **api** — [#97](https://github.com/emrys-health/afon/issues/97) Provide API script afon.sh
- **devops** — [#96](https://github.com/emrys-health/afon/issues/96) Set up namespace on Docker Hub
- **devops** — [#95](https://github.com/emrys-health/afon/issues/95) Provision Linux VM on AWS EC2
- **devops** — [#94](https://github.com/emrys-health/afon/issues/94) Setup GitHub workflow for acceptance tests on Linux
- **devops** — [#92](https://github.com/emrys-health/afon/issues/92) Document (or automate) steps for setting up the environment for the 24/7 demo
- **configuration** — [#91](https://github.com/emrys-health/afon/issues/91) Configure use an AWS "service account" with fewer privileges
- **logging** — [#90](https://github.com/emrys-health/afon/issues/90) Remove logging of results
- **devops** — [#89](https://github.com/emrys-health/afon/issues/89) Create docker hub image registry
- **bug** — [#88](https://github.com/emrys-health/afon/issues/88) Forwarded to the wrong page after KeyCloak login
- **configuration** — [#85](https://github.com/emrys-health/afon/issues/85) User Onboarding
- **security** — [#82](https://github.com/emrys-health/afon/issues/82) Add in application config for Spark to prevent writes to arbitrary cloud locations
- **security** — [#81](https://github.com/emrys-health/afon/issues/81) Closing down access within pods
- [#79](https://github.com/emrys-health/afon/issues/79) Create new cloud environments for testing afon deployment
- [#78](https://github.com/emrys-health/afon/issues/78) Upgrade Terraform's Kubernetes Provider
- [#77](https://github.com/emrys-health/afon/issues/77) Configuration of polaris with keycloak
- [#75](https://github.com/emrys-health/afon/issues/75) Use KeyCloak in production, not Google
- [#74](https://github.com/emrys-health/afon/issues/74) Have as much as the environment as possible running locally
- [#73](https://github.com/emrys-health/afon/issues/73) Guacamole should display the desktop of more than one container
- [#72](https://github.com/emrys-health/afon/issues/72) Investigate multitenancy in Spark Connect
- [#70](https://github.com/emrys-health/afon/issues/70) Maintaining user provenance in federated querying
- [#69](https://github.com/emrys-health/afon/issues/69) Destroying Azure hours after it was created fails
- [#68](https://github.com/emrys-health/afon/issues/68) Running tofu destroy times out for AWS
- [#67](https://github.com/emrys-health/afon/issues/67) Allow resource usage stats in AWS
- **bug** — [#65](https://github.com/emrys-health/afon/issues/65) Bug: AWS deployment needs a manual step after deployment
- [#64](https://github.com/emrys-health/afon/issues/64) Have Polaris use RBAC
- [#60](https://github.com/emrys-health/afon/issues/60) Get full stack SRE on Azure
- [#59](https://github.com/emrys-health/afon/issues/59) Create Afon DockerHub image repo
- [#58](https://github.com/emrys-health/afon/issues/58) Add Apache Trino to the project
- [#57](https://github.com/emrys-health/afon/issues/57) Architectural Diagram of end to end solution
- [#55](https://github.com/emrys-health/afon/issues/55) Epic: Logging for access
- [#54](https://github.com/emrys-health/afon/issues/54) Multi-tenanted pixel streaming sessions
- [#52](https://github.com/emrys-health/afon/issues/52) Prevent copy paste
- [#48](https://github.com/emrys-health/afon/issues/48) HTTPS linkage to cloud for each cloud
- [#47](https://github.com/emrys-health/afon/issues/47) chore: Hosted Zone is Hard Coded; abstract out
- [#46](https://github.com/emrys-health/afon/issues/46) The AWS deployment
- [#44](https://github.com/emrys-health/afon/issues/44) chore: bump EKS provider
- [#39](https://github.com/emrys-health/afon/issues/39) Introduce components that monitor the cloud stack
- [#38](https://github.com/emrys-health/afon/issues/38) Remove Prometheus
- [#37](https://github.com/emrys-health/afon/issues/37) Quickstart docs
- [#36](https://github.com/emrys-health/afon/issues/36) Extracting strings to properties
- [#35](https://github.com/emrys-health/afon/issues/35) Persistent intermediate storage
- [#33](https://github.com/emrys-health/afon/issues/33) Demo for TDA
- [#31](https://github.com/emrys-health/afon/issues/31) Implement Multi Factor Authentication
- [#30](https://github.com/emrys-health/afon/issues/30) Use Cilium as the CNI
- [#28](https://github.com/emrys-health/afon/issues/28) Remote Browser Interface
- [#25](https://github.com/emrys-health/afon/issues/25) POC month one - Researcher user story
- [#24](https://github.com/emrys-health/afon/issues/24) Check whether Polaris can enforce permissions beyond what the cloud can deny
- [#23](https://github.com/emrys-health/afon/issues/23) Snowflake as the query engine
- [#22](https://github.com/emrys-health/afon/issues/22) Federated catalogs using polaris in multiple clouds
- [#21](https://github.com/emrys-health/afon/issues/21) Scope PR to Apache Polaris for GCP Federation - issue 3451
- [#19](https://github.com/emrys-health/afon/issues/19) External Catalog: GCP/BigLake
- [#18](https://github.com/emrys-health/afon/issues/18) External catalogs: AWS
- [#17](https://github.com/emrys-health/afon/issues/17) External Catalogs
- [#16](https://github.com/emrys-health/afon/issues/16) Three clouds and snowflake
- [#15](https://github.com/emrys-health/afon/issues/15) HTTPS polaris
- [#14](https://github.com/emrys-health/afon/issues/14) Snowflake Iceberg  tables
- [#13](https://github.com/emrys-health/afon/issues/13) Jupyter security: do not leak Polaris credentials
- [#12](https://github.com/emrys-health/afon/issues/12) Stop Jupyter from initiating connections to the internet other than specified clouds
- [#11](https://github.com/emrys-health/afon/issues/11) Hide Polaris credentials on the Jupyter server
- [#10](https://github.com/emrys-health/afon/issues/10) GCP credentials expire after 24 hours
- [#9](https://github.com/emrys-health/afon/issues/9) Will runs Phil's code
- [#8](https://github.com/emrys-health/afon/issues/8) Smoke test
- [#7](https://github.com/emrys-health/afon/issues/7) Shell scripts to build up a tear down
- [#6](https://github.com/emrys-health/afon/issues/6) Persist Polaris Catalog config to a durable resource
- [#5](https://github.com/emrys-health/afon/issues/5) Vended credentials time out when they should
- [#4](https://github.com/emrys-health/afon/issues/4) Vended credentials only providing access to data polaris provides access to
- [#3](https://github.com/emrys-health/afon/issues/3) Tighten security on Polaris
- [#2](https://github.com/emrys-health/afon/issues/2) Vended credentials for Azure/GCP service
- [#1](https://github.com/emrys-health/afon/issues/1) Vended credentials from cloud to local
