# Acceptance tests

The acceptance tests in `afon-acceptance` verify cross-cloud behaviour works correctly — without requiring a deployed
cluster. 
By running the apps locally in docker containers, they only require access to the cloud storage resources.

By default, **the access, users and signing specs are run**. 
The profiles of [afon-acceptance/pom.xml](../afon-acceptance/pom.xml) select them by their tags and packages, in two
ways:

| Profile | Specs | Tag | By default |
|---|---|---|---|
| `access` | the access, forbidden and external table specs of every cloud | `Access`, `Forbidden`, `External` | on |
| `aws`, `azure`, `gcp` | the access, forbidden and external table specs of that cloud | `Aws`, `Azure`, `Gcp` | off |
| `users` | the onboarding of users in KeyCloak and Polaris (it uses an AWS catalog, but could use another cloud's) | `Users` | on |
| `signing` | the signing of images and their verification at admission, in a kind cluster, see [below](#image-signing-test) | `Signing` | on |
| `project` | the projects: the clients, groups and tokens of the central identity, in a KeyCloak container, and what a project asks of a cloud (the store of its state, and its names accepted by the cloud), which use the real tools of the cloud: `aws`, `az` or `gcloud`, logged in | `Project` | off, for now |
| `identity` | of those, the projects in the central identity, in a KeyCloak container and a Mailpit one, and what a Data Provider grants a project, in a Polaris container that trusts that KeyCloak, which need only docker, run for AWS alone as KeyCloak does not know the cloud | `ProjectIdentity` | off, for now |
| `cloud` | of those, what a project asks of a cloud, which uses the tools of the cloud (`aws`, `az`, `gcloud`), logged in | `ProjectCloud` | off, for now |

- **Disable categories** by deactivating their profiles, with a `-` before the name: everything else is still run.
- **Select** by activating profiles: only the specs of those given are run, and the clouds are only selected this way.
- **Exclude a cloud** with `-aws`, `-azure` or `-gcp`, which `afon.sh` does not give to Maven as profiles: every spec tagged with that cloud, of any
  kind (access, project and others), is left out of whatever else is run.  With Maven alone, give the tags:
  `-Dacceptance.exclude=health.emrys.afon.acceptance.tags.Gcp`.

```shell
./afon.sh -a build -bp acceptance                         # all the acceptance tests
./afon.sh -a build -bp acceptance,access                  # only the access specs, of all the clouds
./afon.sh -a build -bp acceptance -c <cloud>              # only the access specs of the cloud <cloud> (the profile aws, azure or gcp)
./afon.sh -a build -bp acceptance,-signing                # all but the signing test
./afon.sh -a build -bp acceptance,-gcp                    # all but the specs of GCP, of every kind
./afon.sh -a build -bp acceptance,project,-gcp,-azure     # only the project specs, but not those of GCP or Azure
./afon.sh -a build -bp acceptance,signing                 # only the signing test
./afon.sh -a build -bp acceptance,signing -c gcp          # only the signing test and the specs of GCP
./afon.sh -a build -bp acceptance,project                 # only the project specs, those of every cloud included
```

## In the container, before a commit

The specs that need only docker can be run in the `afon-base` image, as the `acceptance-tests-container` workflow runs
them on GitHub, with `scripts/docker/afon/afon-docker.sh`. It runs a command in the image with the host network and the
docker socket, which the specs need as they assume that `localhost` is the Docker host, the repository as `/work`, your
`~/.m2`, your `~/.afon` as `/tmp/afon`, and, with `--cloud`, what your login to the cloud left
(`~/.aws` and the AWS variables, `~/.azure`, `~/.config/gcloud`):

```shell
# the identity specs of the projects: the modules are installed first, then the specs are run, with their log in ~/.afon/logs
scripts/docker/afon/afon-docker.sh -- 'mvn -B -ntp -q -pl afon-acceptance -am -DskipTests install \
  && mvn -B -ntp -pl afon-acceptance test -Pidentity -Dafon.home=/tmp/afon -Dafon.logging.console=OFF'
scripts/docker/afon/afon-docker.sh --cloud aws          # a shell in the container, logged in as you are, to run what you want
scripts/docker/afon/afon-docker.sh --image emryshealth/afon-base:1.0-SNAPSHOT --afon-home /tmp/my-afon --cloud azure -- 'az account show'
```

The image is `emryshealth/afon-base:<version of the pom>` unless `--image` gives another, such as one built here with
`scripts/docker/afon/build.sh base`. The signing spec drives the docker client, which the image does not have, so put it
in first, as the workflow's step does. The script can also be sourced, for its function
`afon_docker '<script>' [<docker run option>...]`, which the workflow uses.

## Access specs

The `AbstractAccessSpec` demonstrates the full lifecycle:

1. **Create catalog** — POST to `/api/management/v1/catalogs` with cloud-specific JSON
2. **Verify catalog** — GET to confirm Polaris acknowledges it
3. **Grant catalog admin** — PUT to assign admin roles
4. **Create namespace** — `CREATE NAMESPACE IF NOT EXISTS aws.acceptancetests`
5. **Write data** — `spark.createDataFrame(...).writeTo(tableNameFQN).create()`
6. **Read data** — `spark.read.table(tableNameFQN)` and verify row count
7. **Register table** — GET to confirm Polaris knows about the table
8. **Cross-cloud join** — `SELECT * FROM aws_table AS x INNER JOIN gcp_table AS y ON x.id = y.id`

Test specs include:

- [AwsAccessSpec](../afon-acceptance/src/test/scala/health/emrys/afon/acceptance/aws/AwsAccessSpec.scala) — write and
  read Iceberg tables via AWS Polaris to s3
-
  [AwsAccessForbiddenSpec](../afon-acceptance/src/test/scala/health/emrys/afon/acceptance/aws/AwsAccessForbiddenSpec.scala)
  — verify that access to forbidden buckets is denied for AWS
- [AzureAccessSpec](../afon-acceptance/src/test/scala/health/emrys/afon/acceptance/azure/AzureAccessSpec.scala) — write
  and read via AWS Polaris to Azure
-
  [AzureAccessForbiddenSpec](../afon-acceptance/src/test/scala/health/emrys/afon/acceptance/azure/AzureAccessForbiddenSpec.scala)
  — verify that access to forbidden buckets is denied for Azure
- [GcpAccessSpec](../afon-acceptance/src/test/scala/health/emrys/afon/acceptance/gcp/GcpAccessSpec.scala) — write and
  read via AWS Polaris to GCP
-
  [GcpAccessForbiddenSpec](../afon-acceptance/src/test/scala/health/emrys/afon/acceptance/gcp/GcpAccessForbiddenSpec.scala)
  — verify that access to forbidden buckets is denied for GCP
-
  [AwsGlueExternalTableSpec](../afon-acceptance/src/test/scala/health/emrys/afon/acceptance/aws/AwsGlueExternalTableSpec.scala)
  — cross-cloud: federated AWS Glue catalog access
-
  [AzureExternalTableSpec](../afon-acceptance/src/test/scala/health/emrys/afon/acceptance/azure/AzureExternalTableSpec.scala)
  — cross-cloud: Spark talks to AWS Polaris which federates to Azure Polaris
- [GcpExternalTableSpec](../afon-acceptance/src/test/scala/health/emrys/afon/acceptance/gcp/GcpExternalTableSpec.scala) —
  cross-cloud: Spark talks to AWS Polaris which federates to GCP Polaris

## Users spec

[UsersSpec](../afon-acceptance/src/test/scala/health/emrys/afon/acceptance/users/UsersSpec.scala) checks the onboarding
of users, and that a
user only gets the catalogs they are authorised for. It starts KeyCloak and Polaris in Docker, onboards users in both
with
`ConfigureUsersMain`, as `configure-users` does, and has a user try `CREATE NAMESPACE` on a catalog through the shared
Spark session. A
user denied access gets Polaris' `ForbiddenException` (403, a role but not the privilege) or `NotAuthorizedException`
(401, no role on the
catalog). It exercises the authorisation of Polaris only, not the storage, so the catalogs are ad hoc ones on the bucket
of the AWS
forbidden catalog, which the spec does not read; it could as well use another cloud's.

- **Users should not see catalogs they should not** — a user whose authorisation is withheld cannot create a namespace.
- **Users should not see catalogs authorised only for other users** — with one user authorised for one catalog and
  another for all, the
  first can use their catalog and not the other (ticket 225: all the users used to share one principal role).
- **Granting catalog privileges** — a principal that has not been permissioned is denied; once configured it is allowed;
  and configuring it for a second catalog does not revoke its access to the first (ticket 117).
- **Configuring the users should be idempotent** — configuring the users again for an existing catalog gives no errors.

It is the `users` profile, on by default, so it is left out with `-bp acceptance,-users` and run alone with
`-bp acceptance,users`. It needs Docker, and the AWS config of the catalogs, but runs no cloud storage.

## Image signing spec

[ImageSigningSpec](../afon-acceptance/src/test/scala/health/emrys/afon/acceptance/signing/ImageSigningSpec.scala) checks
the signing of
Docker images and their verification at admission, in a throwaway [kind](https://kind.sigs.k8s.io) cluster, so it needs
no cloud. It:

1. creates a kind cluster (with its own kubeconfig, not yours), a local registry joined to its network, and installs
   Kyverno from the chart
   the stacks vendor;
2. pushes one image to the registry three times, and signs the copies with the signer of `docker-image --sign`, one with
   a key, one with
   another key, and leaves the third unsigned;
3. applies the two Kyverno policies of the `Kyverno` component for the first key, to a namespace labelled `audit` and
   another labelled
`enforce`, and checks that the enforced one rejects the unsigned image and the one signed with the other key, and admits
   the signed one,
   and rejects a pod whose init container is not signed, while the audited one admits all of them;
4. relabels the audited namespace `enforce`, the rollout from Audit to Deny, and checks that it now rejects the unsigned
   image; then removes
   the label of the enforced namespace, the break-glass, and checks that it admits it again;
5. limits the egress of the Kyverno admission controller to DNS and the API server with a `NetworkPolicy`, and checks
   that it then cannot
verify an image, and, once the registry is allowed too and nothing else (no KMS, no transparency log), that it verifies
   and admits it.

The public key the policies verify with is the one `docker-image --public-key` exports, read back the way the Kyverno
component reads it.

Admission is checked with server-side dry runs of `kubectl run`, which run the admission webhooks and create nothing. It
needs `docker`,
`kind`, `kubectl`, `helm` and `cosign` installed, and fails, saying which are missing, if not
(leave the spec out with `-bp acceptance,-signing`). It pulls the Kyverno images, so it
takes a few minutes. It is part of the default acceptance tests, left out with `-bp acceptance,-signing`, and
alone with the profile `signing` (`./afon.sh -a build -bp acceptance,signing`).

## Continuous integration

The [acceptance-tests](../.github/workflows/acceptance-tests.yml) workflow runs the same
`./afon.sh -a build -bp acceptance` command on the self-hosted Linux runner. It is triggered on push and
pull request to `main`, nightly at 03:00 UTC, and manually via `workflow_dispatch` — the manual trigger
takes a `cloud` input (`all`, `aws`, `azure` or `gcp`) which maps to the `--cloud` flag.

Because the specs write to shared buckets and catalogs, the workflow uses a `concurrency` group so that
only one run executes at a time.

### In the container, on GitHub

The [acceptance-tests-container](../.github/workflows/acceptance-tests-container.yml) workflow runs specs in the
`afon-base` image on a
**GitHub-hosted runner**, which has the tools of the clouds, the docker client and the rest. It is run by hand
(`workflow_dispatch`), and leaves
[acceptance-tests](../.github/workflows/acceptance-tests.yml) as it is. Its inputs:

| Input | Meaning |
|---|---|
| `cloud` | the cloud of the stage `acceptance` (`aws` by default, `azure` or `gcp`): the one it logs in to, and whose vault its config is pulled from. The stages of the project specs of a cloud use that cloud |
| `config_env` | the env of the config snapshot, else the repository variable `SMOKE_TESTS_CONFIG_ENV`, else `emrys2`. Give it explicitly if that variable is `emrys3`, which is reserved for CI |
| `config_tag` | the tag of the snapshot, else the repository variable `SMOKE_TESTS_CONFIG_TAG`, else `current` |
| `stages` | `all` (the default), `acceptance`, `aws project specs`, `azure project specs` or `gcp project specs` |
| `image`, `image_tag` | the `afon-base` image, and its tag (the project version of the ref by default) |

It runs in four stages, one after the other, each a job, as one job can log in to one cloud only:

| Stage | Specs | Maven |
|---|---|---|
| `acceptance` | what `./afon.sh -bp acceptance` runs: the access, users and signing specs | the default profiles |
| `aws project specs` | the project specs of the central identity, in a KeyCloak container, and what a project asks of AWS | `-Pidentity,cloud`, with the package of AWS |
| `azure project specs` | what a project asks of Azure | `-Pcloud`, with the package of Azure |
| `gcp project specs` | what a project asks of GCP | `-Pcloud`, with the package of GCP |

The identity specs are run for AWS alone, as KeyCloak does not know the cloud, and the package given to the profile `cloud`
(`-Dacceptance.cloud.suites.on`) limits it to the project specs of the cloud of the stage, whose tools are logged in. A stage
is run whatever the ones before did, to see what each does. The
stages are one after the other, as those of a cloud share its config and stores.

Each job logs in to the cloud by OIDC, with the GitHub environment `smoke-tests-<cloud>` that the smoke tests use, so that
it has no stored credentials
and needs no setup of its own, see [GitHub workflows](github_workflows.md#smoke-tests-workflows). It then pulls the
config from the vault
(`config-vault pull`) and masks its secrets, as the log is public. The specs run in a container of the image started with
`docker run --network host`
and the runner's docker socket, as `afon-docker.sh` does (see [above](#in-the-container-before-a-commit)), because they
assume that `localhost` is the Docker host.
The log of the specs goes to `afon.log` in the logs dir of the afon home, not to the console, and
at the end it is pushed to
the cloud's logs store under the tag `<run id>-<attempt>` (`logs-store`), the reports are uploaded as an artifact, and
the config is removed
from the runner.

Runs do not overlap (concurrency group `acceptance-tests-container`), as the stages share the config and stores of the clouds.

### Runner requirements

The runner must have a Docker daemon reachable by the runner user, since the specs start KeyCloak,
Polaris and Trino via Testcontainers, and `kind`, `kubectl`, `helm` and `cosign` for the image signing spec, which
otherwise fails. Java 17 is provisioned by `actions/setup-java`. The runner
itself is installed and registered by [scripts/github/runner.sh](../scripts/github/runner.sh), either
by hand or through the `github` role of the ansible playbook below.

The runner also has to be big enough to hold the workload: the specs run a `local[4]` Spark driver
alongside the four containers, which needs 8GB of memory (16GB comfortably) and 30GB of disk. Below
that the build dies in javac with `OutOfMemoryError: Java heap space` before any spec runs, since the
default max heap is a quarter of the machine's RAM.

The tools the workflow needs — docker, maven, a JDK 17, and the shell tools used by `afon.sh`
(git, curl, unzip, perl, jq) — are installed by the ansible playbook in
[scripts/ansible](../scripts/ansible/README.md):

```shell
cd scripts/ansible && ansible-playbook runner-setup.yml
```

To report what a runner currently has installed and whether it is big enough, without changing it:

```shell
cd scripts/ansible && ansible-playbook runner-setup.yml --tags verify
```

### Config secrets

The workflow reconstructs `$AFON_HOME/config` from repository secrets — one base64-encoded secret per
config file, named after the file:

| Config file               | Secret                    |
|---------------------------|---------------------------|
| `afon.properties`         | `AFON_PROPERTIES`         |
| `afon-aws.properties`     | `AFON_AWS_PROPERTIES`     |
| `afon-azure.properties`   | `AFON_AZURE_PROPERTIES`   |
| `afon-gcp.properties`     | `AFON_GCP_PROPERTIES`     |
| `secret.properties`       | `SECRET_PROPERTIES`       |
| `secret-aws.properties`   | `SECRET_AWS_PROPERTIES`   |
| `secret-azure.properties` | `SECRET_AZURE_PROPERTIES` |
| `secret-gcp.properties`   | `SECRET_GCP_PROPERTIES`   |
| `catalogs.properties`     | `CATALOGS_PROPERTIES`     |
| `catalogs-aws.properties` | `CATALOGS_AWS_PROPERTIES` |
| `catalogs-azure.properties` | `CATALOGS_AZURE_PROPERTIES` |
| `catalogs-gcp.properties` | `CATALOGS_GCP_PROPERTIES` |
| `users.csv`               | `USERS_CSV`               |
| `users-acl.csv`           | `USERS_ACL_CSV`           |
| `whitelist.yaml`          | `WHITELIST_YAML`          |

base64 is used so that multi-line values such as `SNOWFLAKE_PRIVATE_KEY` and
`GOOGLE_APPLICATION_CREDENTIALS` survive the round trip byte for byte.

The `USER_ID` in `secret.properties` must name one of the users in `users.csv`, which the tests authenticate as,
with its password read from there.  Check it with `./afon.sh -a config-user`
(see [config-user](configuration.md#command-config-user)) before publishing.

Publish them from a local config dir using action `github-secrets`:
```shell
./afon.sh -a github-secrets
```
which needs the `gh` CLI (see [gh prerequisites](#gh-prerequisites)):

```shell
./afon.sh -a github-secrets -- push --dry-run # reports what would be published
./afon.sh -a github-secrets push               # publishes all config files, overwriting existing secrets
./afon.sh -a github-secrets list               # lists the secrets set on the repo
```

The script args are given as positional args after the action.  Any that starts with `-` needs a `--` before it, as
above, so that `afon.sh` does not take it for one of its own options.  They can also be given in one quoted string with
`-sa`, eg `-sa "push --dry-run"`.

Empty config files (eg an unused `catalogs-<cloud>.properties`) get no secret, as GitHub secrets cannot be empty.

#### gh prerequisites

The action drives the GitHub CLI, so it needs:

- **A recent `gh` on the `PATH`**, as it uses `gh secret`, `gh variable` and `gh api`.  The `gh variable` commands are
  the newer ones.
- **A login**: `gh auth login`, or a `GH_TOKEN` env variable for non-interactive use.  Check it with `gh auth status`.
  A classic token needs the `repo` scope.  A fine-grained token needs read and write on the repo permissions
  Secrets, Variables and Administration, the latter to create the GitHub environment.  If the org enforces SAML SSO,
  the token must also be authorized for it.
- **Admin access to the repo**, to create the GitHub environment on the first `push --env <env>`.  Once it exists, write
  access is enough to set its secrets and variables.
- **A plan that supports environments** when using `--env`: GitHub environments are available for public repos, but
  private repos need a paid plan (Pro, Team or Enterprise).  Without one, `--env` fails at the environment step,
  whereas `push` to the repository secrets still works.

The target repo does not depend on the current dir, so the action works from any dir, including the cli dir that
`afon-cli.sh` runs from.  It is the first of: option `--repo <owner/repo>`, env variable `GH_REPO`, else
`emrys-health/afon`, and is reported as `Using repo ...`.  A fork needs to give its own.

The quickest check that the login, scopes and repo access are fine is the read-only action `list`:
```shell
./afon.sh -a github-secrets -- list --env <env>
```
which does not check the creation of the environment, which only happens on the first `push` to it.

#### Config envs

Without an env, `push` publishes whatever the `config` dir currently points to as **repository** secrets, so
there is room for only one config.  To hold several [config envs](configuration.md#config-env), publish each
`config-<env>` dir to the
[GitHub environment](https://docs.github.com/en/actions/managing-workflow-runs-and-deployments/managing-deployments/managing-environments-for-deployment)
of the same name, which is created if needed (this needs admin access to the repo):

```shell
./afon.sh -a github-secrets -- push --env <env>  # publishes config-<env> as secrets of environment <env>, whichever env is active
./afon.sh -a github-secrets -- list --env <env>  # lists the secrets of environment <env>
./afon.sh -a github-secrets -- delete --env <env>  # removes the secrets, and the variable AFON_CONFIG_BUNDLE of an earlier version, if set
```
The secrets keep the names in the table above.  The env can also be given by the global `--config-env`, `--env` or
`AFON_ENV` of `afon.sh`, but note that these also switch the `config` symlink to that env, whereas the `--env` after
`--` is the script's own and leaves the active env alone.

The workflows have a `config_env` input, which runs the job in the GitHub environment of that name.  Its
secrets take precedence over the repository ones of the same name, so anything not published to the environment
falls back to the repository secret.  Left blank, as on `push` triggers, the job uses the repository secrets, as before.

#### Retrieving the config

GitHub secrets are write-only, so the config cannot be read back from them.  To keep a copy of a config env and retrieve
it onto a machine, use [config-vault](configuration.md#command-config-vault), which stores all the config files, the
empty ones
included, in the secret store of a cloud under a tag, and restores them by it:

```shell
./afon.sh -a config-vault push <tag> -e <env> -c <cloud>
./afon.sh -a config-vault pull <tag> -e <env> -c <cloud>
```

The smoke tests pull their config the same way.