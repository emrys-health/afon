# Stacks

## Pre-requisites

### Afon entry point

You can choose one of the Afon [entry points](afon_entry_points.md).

### Setup Local Env

You need to have set up you [local env](local_setup.md).

## Stack deployment

To deploy a stack, using the CLI command, we run [manage-stack](#manage-a-stack) with the `deploy` action, eg:

```shell
afon-cli.sh manage-stack deploy aws-full
afon-cli.sh manage-stack deploy azure-polaris
afon-cli.sh manage-stack deploy gcp-polaris
afon-cli.sh manage-stack deploy gcp-keycloak
```

**NOTE:** To run `manage-stack` you need to be logged in with the corresponding [cloud cli](cloud.md).

**IMPORTANT:** `manage-stack` uses `$AFON_CDKTF` as its `tofu` state dir, so if you deploy or setup a stack (ie
deploy a stack plus configure the Polaris catalogs) you must take care not move your `$AFON_CDKTF` until the teardown of
the stack, other `tofu` will not know the information to destroy the stack.

Of the actions, `deploy` just deploys the stack (waiting for DNS to propagate) and `setup` does the deployment and
configures the Polaris catalogs.

### Manage a stack

Every action (`deploy`, `setup` and `delete`, including `delete <cloud>-all`) starts with the step `check_<cloud>_login`
(`check_aws_login`, `check_azure_login` or `check_gcp_login`), which fails in about a second, naming the command to log
in, if the CLI of the stack's cloud has no valid login (`aws sts get-caller-identity`, `az account get-access-token` or
`gcloud auth print-access-token`), rather than failing partway through a deploy or a destroy.  It checks the credentials
only, not their permissions.  A [flow](#run-a-flow-of-stacks) checks the cloud of each of its items.  Resuming from a
later step skips it.

A single command manages any stack, given an action and a stack id:
```shell
afon-cli.sh manage-stack <action> <stack-id> [<step>] [--replace]  # run without args to list the stack ids and their actions
```
where:
- `<action>` is one of `delete`, `deploy` or `setup`;
- `<stack-id>` is `<cloud>-<name>`, eg `aws-keycloak`, named as `validate-stack` lists the stacks. It can also be
  `<cloud>-<role>`, the stack of the cloud with that role in `stacks.yaml` (`data`, `identity` or `tre`), eg
  `aws-tre`, unless a stack is defined under that id, so that it works whatever the ids are. `validate-stack`,
  `aws-cluster-cleanup` and the other commands taking a stack id accept it too, and so do the scripts (`aws-create`,
  `aws-cluster`, `tofu-plan`, the kube estimator and so on), which, as their name has the cloud, also take the role
  alone, eg `aws-create tre`. Every defined stack is listed: with the bundled `stacks.yaml`, `aws-full`, `aws-keycloak`,
  `aws-polaris`, `aws-snowflake`, `azure-full`, `azure-keycloak`, `azure-polaris`, `gcp-full`, `gcp-keycloak` and
  `gcp-polaris`, and, to delete every stack of a cloud, `<cloud>-all`, eg `aws-all`;
- `<step>`, if given, is the step from which to resume a failed run (see
  [Resume a failed stack deployment](#resume-a-failed-stack-deployment-from-a-specific-step));
- `--replace`, if given, lets `deploy` and `setup` delete the other stacks conflicting with the stack, see
  [stacks side by side](#stacks-side-by-side).  With `afon.sh`, pass it after `--`, eg
  `./afon.sh -a manage-stack -- deploy aws-full --replace`.

For example:
```shell
afon-cli.sh manage-stack setup aws-keycloak
afon-cli.sh manage-stack deploy aws-full wait_on_polaris_and_keycloak_for_cloud_aws
afon-cli.sh manage-stack delete aws-full
```
With `afon.sh`, pass the same args positionally, eg `./afon.sh -a manage-stack setup aws-keycloak`.

To run a scenario on a stack that is set up, ie what its components can be asked to run beyond setting up, use
```shell
afon-cli.sh manage-stack run <stack-id> [<scenario> [<step>]]
```
Without a `<scenario>` it lists those of the stack, and `<step>` resumes a failed run.  For example `aws-snowflake` has
`reading-aws`, `reading-azure`, `reading-gcp` and `writing-azure`, which replace the `deploy-snowflake-*` commands.
Setting up the stack and running a scenario is the [flow](#run-a-flow-of-stacks) `snowflake-<scenario>`:
```shell
afon-cli.sh manage-stack run snowflake-reading-azure --replace
```

The previous per-stack commands, `deploy-*-stack`, `setup-*-stack` and `delete-*-stack`, are gone, as are those spanning
two clouds: use `manage-stack`, eg `manage-stack delete <stack-id>`, or `manage-stack delete <cloud>-all` for every stack
of a cloud, eg `aws-all`.  What spans stacks is a scenario, eg `manage-stack run aws-full external-azure`, run once the
stacks it needs are set up, or a [flow](#run-a-flow-of-stacks), eg `manage-stack run cross-cloud-azure`, which sets them
up first.

### Run a flow of stacks

A flow is a composed run: a named, ordered list of actions on stacks and scenarios, run in order with one command,
stopping at the first failure.  `run` takes either a stack id and a scenario, or a flow name, which is never a stack id:
```shell
afon-cli.sh manage-stack run                                      # lists the flows and their items
afon-cli.sh manage-stack run <flow> [<item>:<step>] [--replace] [--dry-run]
```
- `--replace` applies to every `deploy` and `setup` item;
- `--dry-run` lists the steps of the whole flow, grouped by item, without running them;
- `<item>:<step>` resumes from a step, as step names repeat across items.  A failed flow reports the step to resume from,
  and the items that did not run, eg
  `afon-cli.sh manage-stack run cross-cloud-azure 2:deploy_complete_for_azure_polaris`.

The flows are:
- `aws-full-and-azure-polaris`: `setup aws-full`, `setup azure-polaris`;
- `aws-keycloak-and-polaris`: `setup aws-keycloak`, `setup aws-polaris`;
- `gcp-keycloak-and-polaris`: `setup gcp-keycloak`, `setup gcp-polaris`;
- `azure-and-gcp-polaris`: `setup azure-polaris`, `setup gcp-polaris`;
- `azure-keycloak-and-polaris`: `setup azure-keycloak`, `setup azure-polaris`;
- `cross-cloud-azure`: `setup aws-full`, `setup azure-polaris`, then `run aws-full external-azure`;
- `snowflake-<scenario>`, ie `snowflake-reading-aws`, `snowflake-reading-azure`, `snowflake-reading-gcp` and
  `snowflake-writing-azure`: `setup aws-snowflake`, then `run aws-snowflake <scenario>`;
- `snowflake-reading-all`: just the three reading runs in a row, on an `aws-snowflake` that is already set up.

They are defined in `stack-flows.yaml` (`afon-ops/src/main/resources/stack-flows.yaml`, bundled in the jar), and
validated when used: the stacks, scenarios and actions must exist, a scenario runs on a stack no earlier item deleted (a
flow may be just a chain of runs on stacks already set up), and a later item must not delete a stack an earlier one
leaves running, by conflicting with it. Each flow has a generated document, under `flow_*.md`.

#### Define your own flows

A `stack-flows.yaml` in the config dir (`$AFON_HOME/config`) **replaces** the bundled one entirely, rather than adding to
it, so start from a copy, which this exports there (without overwriting an existing file):
```shell
afon-cli.sh manage-stack run --export-flows
```
Each flow is a name, which is not the id of a stack, and a list of items, each one action (`delete`, `deploy`, `setup` or
`run`) on a stack, and a `scenario` for `run`:
```yaml
flows:
  my-flow:
    - setup: {cloud: aws, role: tre}                 # the stack of the cloud with the role in stacks.yaml
    - setup: {stack: aws-lab}                        # a stack by its id
    - run: {cloud: aws, component: Snowflake, scenario: reading-aws}   # the stack of the cloud that deploys the component
```
A stack is named by its id (`stack`), or by a `cloud` with a `role` (`data`, `identity` or `tre`) or a `component` it
deploys. The bundled flows name stacks by role or component, so that they work whatever the ids in `stacks.yaml`. A flow
whose stacks `stacks.yaml` does not define cannot run: it is not listed, and running it fails, naming the missing stack.
A file that is not valid, eg an unknown action, role, cloud or component, a `run` with no scenario, or a repeated flow,
makes `manage-stack` fail before doing anything, naming the file and the flow. The generated documents (`flow_*.md`) are
made when Afon is built, from the bundled flows only, so a flow of your own has none: list its steps with
`manage-stack run <flow> --dry-run`.

### Stacks side by side

**NOTE:** The AKS cluster, network and identity of an Azure stack are named `<stack-type>-<CLUSTER_NAME>` and
`<stack-type>-<CLUSTER_NAME>-<name>`, eg `keycloak-emrys-cluster` and `keycloak-emrys-cluster-aks-vnet`, as on AWS, so
neither the stacks nor the envs of a resource group collide.  The GKE cluster, VPC, subnet and router of a GCP stack are
likewise named after the stack type, eg `keycloak-<CLUSTER_NAME>`, so the stacks of a project don't either.

Each stack has its own `tofu` state, so stacks run side by side, unless they conflict, ie they hold a common exclusive
resource: the DNS record of a domain name, eg `OIDC_DOMAIN_NAME`, or the pinned egress IP, `AWS_EGRESS_IP`,
`AZURE_EGRESS_IP` or `GCP_EGRESS_IP`, which only one running stack can hold.  So `deploy` and `setup` first delete the
stacks deployed in the cloud that conflict with the stack, including the stack itself.  They only delete the stack
itself, if deployed, unless given `--replace`: if any other stack conflicts, they fail before deleting any, saying what
the other stack already deploys, eg
```
Cannot deploy aws-polaris, as stack aws-full is running and already deploys Polaris at emryspolaris.click (AWS_POLARIS_DOMAIN_NAME).
To deploy aws-polaris, delete it first:
    afon-cli.sh manage-stack delete aws-full
or rerun with --replace to delete it as part of this run.
```
Only a deployed stack, ie with a `tofu` state, can make them fail: a conflicting stack dir without one, eg left from
`validate-stack`, has nothing deployed, so they just delete it. The pinned egress IP, `AWS_EGRESS_IP`, `AZURE_EGRESS_IP`
or `GCP_EGRESS_IP`, is only held, and so only conflicts, when it is set, as is the
keycloak stack's own, `<CLOUD>_KEYCLOAK_EGRESS_IP`. A stack deployed by a project stack, ie with a
`PROJECT_ID` in its config, pins it whatever its definition says, as a project is an env of its own with its own address
(`egressIp` of its `project.yaml`), so even `azure-keycloak` holds the address of the project that deploys it. The [AWS
stack workflow](github_workflows.md#stack-aws-workflow) always runs with `--replace`.

`delete` deletes just the stack, while `delete <cloud>-all`, eg `delete aws-all`, deletes every stack deployed in the
cloud.  The legacy stack of a cloud, deployed before each stack had its own `tofu` state (see [upgrading to per-stack
state](#upgrading-to-per-stack-state-one-off)), may be any stack, so it conflicts with every stack of the cloud, and
`delete` of any stack of the cloud deletes it too.  Likewise, a stack not listed above, eg one deployed from
`validate-stack aws-full` and `tofu-apply`, conflicts with every stack of the cloud.

| Stack | Holds | Runs side by side with |
|---|---|---|
| `aws-keycloak` | `OIDC_DOMAIN_NAME`, `AWS_KEYCLOAK_EGRESS_IP` | `aws-polaris` |
| `aws-polaris` | `AWS_POLARIS_DOMAIN_NAME`, `AWS_EGRESS_IP` | `aws-keycloak` |
| `aws-full` | `OIDC_DOMAIN_NAME`, `AWS_POLARIS_DOMAIN_NAME`, `AWS_JUPYTER_DOMAIN_NAME`, `AWS_EGRESS_IP` | none |
| `aws-full`, with `AWS_KEYCLOAK_EXTERNAL=true` | `AWS_POLARIS_DOMAIN_NAME`, `AWS_JUPYTER_DOMAIN_NAME`, `AWS_EGRESS_IP` | `aws-keycloak` |
| `azure-keycloak` | `OIDC_DOMAIN_NAME`, `AZURE_KEYCLOAK_EGRESS_IP` | `azure-polaris` |
| `azure-polaris` | `AZURE_POLARIS_DOMAIN_NAME`, `AZURE_EGRESS_IP` | `azure-keycloak` |
| `azure-full` | `OIDC_DOMAIN_NAME`, `AZURE_POLARIS_DOMAIN_NAME`, `AZURE_JUPYTER_DOMAIN_NAME`, `AZURE_EGRESS_IP` | none |
| `azure-full`, with `AZURE_KEYCLOAK_EXTERNAL=true` | `AZURE_POLARIS_DOMAIN_NAME`, `AZURE_JUPYTER_DOMAIN_NAME`, `AZURE_EGRESS_IP` | `azure-keycloak` |
| `gcp-keycloak` | `OIDC_DOMAIN_NAME`, `GCP_KEYCLOAK_EGRESS_IP` | `gcp-polaris` |
| `gcp-full` | `OIDC_DOMAIN_NAME`, `GCP_POLARIS_DOMAIN_NAME`, `GCP_JUPYTER_DOMAIN_NAME`, `GCP_EGRESS_IP` | none |
| `gcp-full`, with `GCP_KEYCLOAK_EXTERNAL=true` | `GCP_POLARIS_DOMAIN_NAME`, `GCP_JUPYTER_DOMAIN_NAME`, `GCP_EGRESS_IP` | `gcp-keycloak` |
| `gcp-polaris` | `GCP_POLARIS_DOMAIN_NAME`, `GCP_EGRESS_IP` | `gcp-keycloak` |

The Polaris stacks, `aws-polaris`, `azure-polaris` and `gcp-polaris`, deploy no KeyCloak of their own, but use the
KeyCloak server at `OIDC_DOMAIN_NAME`, which the keycloak stack of the cloud, eg `aws-keycloak`, deploys, so deploy (or
set up) it first, eg:
```shell
afon-cli.sh manage-stack setup aws-keycloak
afon-cli.sh manage-stack setup aws-polaris
```
Their `deploy` and `setup` check first that KeyCloak answers at `OIDC_DOMAIN_NAME`, and fail fast if it doesn't.

The `aws-full` stack deploys its own KeyCloak, so it conflicts with both `aws-keycloak` and `aws-polaris`, unless
`AWS_KEYCLOAK_EXTERNAL=true` is set in `afon-aws.properties` (it is `false` when empty): it then uses the KeyCloak
`aws-keycloak` deploys, like `aws-polaris`, so it runs side by side with `aws-keycloak`, and its `deploy` and `setup`
likewise check first that KeyCloak answers.

`AWS_EGRESS_IP`, `AZURE_EGRESS_IP` and `GCP_EGRESS_IP` pin the egress IP of the Polaris and full stacks.  The keycloak
stacks run beside the Polaris ones, so pin theirs to an address of their own, `AWS_KEYCLOAK_EGRESS_IP`,
`AZURE_KEYCLOAK_EGRESS_IP` or `GCP_KEYCLOAK_EGRESS_IP`, if set, eg so that the database allows it once, with
`db-whitelist`.  Left empty, the cloud allocates one, which changes when the cluster is rebuilt.

On Azure it is the same with `azure-keycloak` and `AZURE_KEYCLOAK_EXTERNAL=true` in `afon-azure.properties` (it is
`false` when empty): `azure-full` then uses the KeyCloak `azure-keycloak` deploys, so it runs side by side with it, and
its `deploy` and `setup` check first that KeyCloak answers. The KeyCloak domain `OIDC_DOMAIN_NAME` must then have its DNS
zone in the Azure resource group, which `afon-cli.sh dns-create-zones azure azure-keycloak` creates, once `azure-create`
has created the resource group.

### A KeyCloak domain name per cloud

`OIDC_DOMAIN_NAME` in `afon.properties` is the domain name of the KeyCloak of every cloud, so the KeyCloak stacks of
different clouds, eg `aws-keycloak` and `azure-keycloak`, conflict, and moving an env from one cloud to another means
moving its DNS to the zone of the new cloud.  To give a cloud a KeyCloak of its own, set `<CLOUD>_OIDC_DOMAIN_NAME`, ie
`AWS_OIDC_DOMAIN_NAME`, `AZURE_OIDC_DOMAIN_NAME` or `GCP_OIDC_DOMAIN_NAME`, in its `afon-<cloud>.properties`.  The domain
name of a cloud is that property if it is set and not blank, else `OIDC_DOMAIN_NAME`, so existing configs behave as
before.  Everything of the cloud then uses it: its KeyCloak stacks, which hold it, so those of two clouds with different
domain names no longer conflict; the Polaris stacks that use that KeyCloak; the DNS zone and certificate of the cloud
(each domain needs its own, eg on AWS a hosted zone named after it and an ACM certificate, see [DNS
config](dns_config.md)); and the checks, `check-oidc <cloud>`, which also shows a token with `--token`, and the status
and smoke scripts.

`OIDC_ISSUER_URL` is a template, in which `[OIDC_DOMAIN_NAME]` stands for the domain name of the cloud, so the issuer
follows it.  The host of the issuer must be the domain name of the cloud, else the stack fails to synthesise.

Each cloud's KeyCloak has its own users and tokens, so a client authenticates with the KeyCloak of the cloud hosting the
Polaris it calls, whichever cloud it runs from: the ops commands, which take the cloud, and the smoke tests use the
domain name of that cloud, and a federated (external) catalog, eg `azure_external` of the AWS Polaris, gets its token
from the KeyCloak of the cloud hosting the remote Polaris, here Azure.  The users the flow authenticates as must
therefore be configured in that KeyCloak too (`configure-users <cloud>`).

### Upgrading to per-stack state (one-off)

Stacks used to be deployed per cloud: all the stacks of a cloud shared one plan `$AFON_CDKTF/stacks/<cloud>` and one
`tofu` state `$AFON_CDKTF/terraform.<cloud>.tfstate`, eg `stacks/azure` and `terraform.azure.tfstate`.  They are now
deployed per stack id, each with its own plan `stacks/<stack-id>` and state `terraform.<stack-id>.tfstate`, eg
`stacks/azure-polaris` and `terraform.azure-polaris.tfstate`.

A stack deployed before the change, ie with a `terraform.<cloud>.tfstate`, is the *legacy stack* of its cloud.
`manage-stack` cannot tell which stack it is, so it treats it as conflicting with every stack of the cloud.  Hence the
first `deploy` or `setup` of any stack of a cloud with a legacy stack fails, before deleting anything, eg:
```
Cannot deploy azure-polaris, as the legacy stack azure, deployed before each stack had its own tofu state, may be any stack.
To deploy azure-polaris, delete it first:
    afon-cli.sh manage-stack delete azure-polaris
or rerun with --replace to delete it as part of this run.
```
This is a **one-off per cloud, per cdktf dir**: once the legacy stack of a cloud is deleted, it is gone for good, and
from then on every stack of the cloud has its own state.  Each cdktf env (see [cdktf-switch](#command-cdktf-switch)) has
its own legacy stacks, so it happens once in each env.  Either:
- rerun with `--replace`, which deletes the legacy stack and then deploys the stack, eg
  `afon-cli.sh manage-stack setup azure-polaris --replace`, or
- delete it first, as `delete` of any stack of the cloud deletes the legacy stack too, eg
  `afon-cli.sh manage-stack delete azure-polaris`, then deploy the stack as usual.

To see whether a cdktf dir still has legacy stacks, look for `terraform.<cloud>.tfstate` files, where
`<cloud>={aws,azure,gcp}`:
```shell
ls $AFON_CDKTF/*.tfstate
```
A legacy `stacks/<cloud>` dir without a `terraform.<cloud>.tfstate`, eg left from synthesising a stack without deploying
it, has nothing deployed, so it doesn't make `deploy` or `setup` fail: they just delete it. On AWS, the stacks now also
name their components from `<stack>-<CLUSTER_NAME>` rather than `CLUSTER_NAME`, see [AWS](#aws): the legacy stack keeps
its old names until it is deleted, which its own plan and state take care of. The [AWS stack
workflow](github_workflows.md#stack-aws-workflow) runs with `--replace`, so it deletes the legacy stack of its runner's
cdktf dir on its first run, without failing.

### Validate a stack's config

To validate a stack's config without deploying it, eg that the config dir has all the properties the stack needs,
you can synthesise just the CDK plan of a stack, which needs no cloud login:
```shell
afon-cli.sh validate-stack <stack>  # eg azure-polaris or aws-full, run without <stack> to list the stacks
afon-cli.sh manage-stack validate <stack>  # the same, as an action on a stack
```
This fails fast, eg with `Property X not found`, if the config is incomplete.  It overwrites the plan in
`$AFON_CDKTF/stacks/<stack-id>` (ie `cdk.tf.json` and `assets`), but not the state file
`$AFON_CDKTF/terraform.<stack-id>.tfstate`, as it doesn't run tofu.  To leave the plan of a running or previous deploy of
the same stack untouched, synthesise into another cdktf dir, eg
`afon-cli.sh --cdktf /tmp/cdktf validate-stack azure-polaris`.

### Status of a stack

To see whether a stack is deployed, as the tofu state in the cdktf dir records:
```shell
afon-cli.sh manage-stack status <stack>  # eg aws-full, or aws-all for each stack of the cloud
```
It is `up`, `down`, `incomplete` (a resource is tainted), `in progress` (the state is locked) or `unknown` (the state
cannot be read).  Nothing is run, and the cloud is not asked.  Give `--env <env>` for the stack of another env, which
switches to it.

### Export a stack in HCL

The plan of a stack is in the Terraform JSON syntax.  To get it in HCL, eg to read it or to take it elsewhere:
```shell
afon-cli.sh manage-stack export-hcl <stack> [<dir>]  # writes <dir>/cdk.tf
```
`<dir>` defaults to `$AFON_CDKTF/stacks/<stack-id>/hcl`.  It synthesises the stack from the config, without deploying it,
and leaves the JSON plan and the state as they are.  The HCL has the backend of the stack, ie its state in the cdktf dir,
and the same secrets as the JSON plan.

A stack is a list of components, eg Polaris, Keycloak, Jupyter, Spark, Trino, deployed to its cloud: see
[Stack composition](architecture.md#stack-composition) for what each stack is made of, and how to define a new one.

### Define your own stacks

The stacks are defined by `stacks.yaml`, bundled in the jar (`afon-cdk/src/main/resources/stacks.yaml`).  To define them
differently, eg to drop a component from a stack or add a stack, put a `stacks.yaml` in the config dir
(`$AFON_HOME/config`).  It **replaces** the bundled one entirely, rather than adding to it, so start from a copy of it,
which this exports to the config dir (without overwriting an existing file):
```shell
afon-cli.sh validate-stack --export-stacks
```
Then edit `$AFON_HOME/config/stacks.yaml`.  Nothing else needs to change:
`validate-stack`, `manage-stack` and its docs (`manage-stack <action> <stack-id> -h`) take their stacks from it.

Each stack is `<cloud>-<name>`, and the ordered list of the components it deploys, each after those before it:
```yaml
stacks:
  aws-lab:
    role: tre                       # optional, see below: the role the stack plays in its cloud, if any
    pinnedEgressIp: true            # optional, default true (or as the stack it extends): holds <CLOUD>_EGRESS_IP, eg AWS_EGRESS_IP, which only one running stack can
    components:
      - name: Keycloak              # deployed unless AWS_KEYCLOAK_EXTERNAL=true, ie the property <CLOUD>_KEYCLOAK_EXTERNAL
        unless: KEYCLOAK_EXTERNAL   # or 'when', to deploy it only if the property is true
      - Polaris
      - Jupyter
      - NetworkPolicies
      - SparkOperator
      - Spark
      - CrdCleanup
  aws-lab-trino:
    extends: aws-lab                # starts with the components of aws-lab, which must be of the same cloud
    components: [Trino]
```
A stack may have a `role`, one of `data` (the data provider, eg Polaris), `identity` (the identity provider, eg
KeyCloak) or `tre` (the trusted research environment, ie all the components).  The code that depends on what a stack is
for, rather than on its id, looks for the stack of the cloud with the role: the flows of `manage-stack run` (eg
`cross-cloud-azure` sets up the `tre` stack of AWS and the `data` stack of Azure), and the checks that say which stack
to set up (eg for KeyCloak to answer).  So the ids are free to name as you like, but a cloud has at most one stack per
role, and a flow whose stacks the file does not define cannot run.  A stack with no role, like `aws-lab`, is managed all
the same; the `role` is not inherited by a stack that `extends` another.  The role `data` was called `catalog`, which is
still accepted, but deprecated.

The components are those of the code, eg `Polaris`, `Keycloak`, `Jupyter`, `Spark`, `Trino`; a file cannot define a new
one. The stacks of a cloud are independent of those of the others.

A stack is validated when loaded, and every command fails before doing anything, naming the file and the entry, if the
file is not valid: a YAML syntax error, an unknown component, cloud or property, a malformed or repeated stack id, an
`extends` of an unknown stack, of another cloud or in a cycle, or components composed wrongly (a component repeated, or
missing one it needs before it).

Try the new stack, which like the others conflicts with those holding the same domain names or egress IP:
```shell
afon-cli.sh validate-stack aws-lab        # synthesises its plan, and checks that it is the same in each JVM
afon-cli.sh manage-stack setup aws-lab
```
`validate-stack` prints the role of the stack, if it has one, and its components as the file defines them, for the config
(those left out by a `when` or `unless` property are not listed), and without a stack lists the stacks of the file.

### Define your own Docker images

The Docker images that the stacks deploy (Polaris, Keycloak, Spark, JupyterHub, Guacamole, ...) are defined by
`docker-images.yaml`, bundled in the jar, so that a version bump or an image pinned by digest is a change of one file,
not of the code.  As with the stacks, a `docker-images.yaml` in the config dir (`$AFON_HOME/config`) **replaces** the
bundled one entirely, rather than adding to it, so start from a copy of it, which this exports to the config dir (without
overwriting an existing file):
```shell
afon-cli.sh docker-image --export
```
Then edit `$AFON_HOME/config/docker-images.yaml`.  A file that is not valid, eg an unknown key or category, a malformed
digest, or an image the code needs that it does not define, fails the commands that use it, naming the file and the
problem.

Each image is under the name the code looks it up by:
```yaml
images:
  keycloak:
    image: quay.io/keycloak/keycloak    # the repository, without the tag
    tag: 26.6.3
    digest: sha256:<64 hex digits>      # optional: pins the image, which is then pulled as image:tag@digest
    category: upstream                  # optional: first-party, upstream or third-party
  polaris:
    image: apache/polaris
    tag: ${polaris.version}             # the version of Polaris that the project builds against
```

The names are those of the bundled file, which the code needs all of; an entry of another name is accepted but nothing
uses it.  The `trino` entry only sets the image tag, the image being that of the vendored Helm chart.

A shell script that needs the reference of an image asks the ops command `docker-image <name>`, eg
`afon-cli.sh docker-image postgres-alpine` prints `AFON_DOCKER_IMAGE=postgres:16-alpine`, as
`scripts/stack/docker-image-source.sh` does for `kube-polaris-db`.  (Run by `afon.sh`, which has no JVM, the script asks
it the same way, a Maven run, so a few seconds slower.)  The system property `afon.docker-images` names a file to use
instead, or `bundled` for only the bundled one.

#### Image pinning

The bundled images are pinned by digest, so that what is pulled is what was pinned, not whatever the tag points to by
then (the digest only fixes the content, it does not say who built it: that is what a [signature](#image-signing) is
for).  The digest is that of the manifest list, so that it holds for each platform.  An image is pulled by its digest,
the tag then only documenting it, so when bumping a tag, update the digest with it, or the old version is still pulled.
`docker-image --pin` looks up in the registries the digest that each tag points to and writes it to the file, leaving the
rest of the file, comments included, as it is (it needs Docker and network access, and writes nothing if a lookup fails):
```shell
afon-cli.sh docker-image --pin keycloak       # after changing its tag: pins it, adding the digest if it has none
afon-cli.sh docker-image --pin                # refreshes the digest of each image that has one
```
It pins the `docker-images.yaml` of the config dir, so export the bundled one to it first (`docker-image --export`),
unless `--file` gives another.  An image that is not to be pinned says why under `unpinned`, eg
`unpinned: only its tag is used, the image being that of the Helm chart`, in place of its `digest`: `--pin` refuses it
with that reason, and `--verify` lists it as not checked with the reason.  `docker-image --verify` only checks, writing
nothing, that the digest of each image that has one is that its tag points to now, and exits with 1, naming the images,
if not: that is, if a tag was changed without its digest, or published again by its registry.  It checks the images in
effect, or those of `--file`, or the named ones:
```shell
afon-cli.sh docker-image --verify
afon-cli.sh docker-image --verify --report verify.md     # also writes a report, as Markdown, or as JSON if named *.json
```
The report is written even when the check fails, for a CI job to keep: it has the result, each image checked with its
status (`ok`, `mismatch`, `unpinned` or `error`) and the pinned and registry digests, and the images not checked with the
reason.  The Polaris images are pinned like the others, although their tag is the version of Polaris the project builds
against (`${polaris.version}`): when that version is bumped, the digest must be updated with it, with
`docker-image --pin polaris polaris-admin-tool`, which pins them at the version now, and `--verify` fails, naming them,
if it was not.  They are pinned because, on a cluster that verifies image signatures, Kyverno rewrites an unpinned image
of a signed deployment to its digest, which the plan would then keep wanting to change back.  The Trino one is unpinned,
only its tag being set, the image being that of the Helm chart.

The tag of the `afon-desktop` image is the version of the project (`${project.version}`), and the bundled file gives it no
digest.  A release builds and pushes the image before its jar, and writes the digest into the file of the jar, with
`scripts/docker/afon/pin-desktop.sh`, so a released jar pins the desktop image of its own version.  A `SNAPSHOT`, or a
build from the source of a release, is unpinned: it pulls what the tag points to, and `docker-image --sign` cannot sign
it, so a namespace that enforces signatures rejects the notebook pods.

The tag of the Spark image likewise begins with the version of Spark the project builds against (`${spark.version}`), which
is also the `sparkVersion` of the Spark cluster and application: when `spark.version` is bumped, build and push the image
of that version with `scripts/docker/spark-connect/build.sh --push`, then pin it with `docker-image --pin spark`, or the old image is still pulled.
Then run `scripts/python/sync-spark-version.sh`, which pins the `pyspark-client` of `scripts/python/pyproject.toml` and `uv.lock`
to it: a test of `afon-cdk` fails if they differ.

To check instead that the images are signed, see `docker-image --verify --signatures` in [Image signing](#image-signing).

The images that the Helm charts of the stacks pull are the charts' own, so they are not in the file.
`docker-image --charts` reports them, from the plans synthesised for the stacks (`validate-stack <stack-id>` makes one),
so with the values the stack gives each chart, eg the Trino tag it overrides: it renders every chart with
`helm template`, which needs helm installed but no cluster, and lists the images of each release, saying if each is
pinned by digest, has a tag only or none, and which the file lists.  The images that only `helm test` pods use are
counted, not listed.
```shell
afon-cli.sh docker-image --charts aws-full azure-full
afon-cli.sh docker-image --charts --report charts.md      # the stacks that are synthesised, also as a report, JSON if named *.json
```

#### Image signing

##### Sign the images

`docker-image --sign` signs the images with [cosign](https://docs.sigstore.dev/cosign/), so that the cluster can be made
to admit only images that we signed.  Each signature covers the digest the image is pinned to, not its tag, so an image
with no digest cannot be signed, and nothing is done if any of the named images cannot be.

It works for one cloud, `--cloud aws|azure|gcp` or else `AFON_CLOUD`, whose properties give:
- `<CLOUD>_IMAGE_REGISTRY`: the registry, with the path in it, to keep the images in, eg
  `123456789012.dkr.ecr.eu-west-2.amazonaws.com/emrys`;
- `<CLOUD>_COSIGN_KEY`: the reference of a key in the KMS of the cloud, as `cosign sign --key` takes it, eg
  `awskms:///alias/afon-image-signing`, which only the deployer role should be able to use.

The `first-party` images are signed where they are.  The others (`upstream` and `third-party`) are first copied to the
registry: the exact content that their pinned digest identifies, whatever their tag points to by now.  The copy goes
under the path of the image without its own registry (`quay.io/keycloak/keycloak` becomes `<registry>/keycloak/keycloak`)
and is signed, after checking that it has the digest of the source.  So what the cluster pulls is in our registry, signed
with our key.

It needs Docker (to read the digest of a copy), cosign 3 (the flags are its own), oras (to copy the images by digest, so
that a copy keeps the digest that is signed, which `docker buildx imagetools create` does not for an image that is a
single manifest), network access and the credentials of the registry and the key. For a key file, its password goes in
`COSIGN_PASSWORD`, empty if it has none, as the command asks for no input.

The signatures are not uploaded to a transparency log, and are stored in the legacy layout, a `sha256-<digest>.sig` tag
of the repository, which Kyverno reads, rather than cosign 3's new bundle format.

`--report` writes a record of the signing, for a CI job to keep: the cloud, registry and key reference, when, and each
image signed with its source, the reference of the image that was signed, with its digest, and whether it was copied.  It
is written even when signing stops on an error, with what was signed before.
```shell
afon-cli.sh docker-image --sign --cloud aws             # every image that has a digest
afon-cli.sh docker-image --sign --cloud aws keycloak    # one image
afon-cli.sh docker-image --sign --cloud aws --report signed.md   # also records the result, as Markdown, or JSON if named *.json
```

To check that the images are signed, without a cluster, `docker-image --verify --signatures` runs `cosign verify` on each
image with the public key of the cloud, `<CLOUD>_COSIGN_PUBLIC_KEY`, where `--sign` put the signature: the image itself
if it is first-party, else its copy in the registry.  It needs cosign and access to the registry, not the private key.
Every image is checked even if one fails, and it exits with 1, naming the images and why (not signed, or signed with
another key), if any does, so a CI job can run it before a deploy:
```shell
afon-cli.sh docker-image --verify --signatures --cloud aws             # every image that has a digest
afon-cli.sh docker-image --verify --signatures --cloud aws keycloak    # one image
afon-cli.sh docker-image --verify --signatures --cloud aws --report signatures.md   # also writes a report, as Markdown, or JSON if named *.json
```

###### Azure: the key and the registry

On Azure the Key Vault key and the ACR are made outside the stack, so that they outlive it, by `azure-signing`, which is
idempotent. Set the properties of `afon-azure.properties` (defaults are provided in the template):
```properties
AZURE_IMAGE_REGISTRY=<acr>.azurecr.io/emrys  # (the ACR name is global: 5 to 50 lowercase letters and digits)
AZURE_COSIGN_KEY=azurekms://<vault>.vault.azure.net/<key>
```
Run as the deployer, ie the principal logged in with `azure-login`:
```shell
afon-cli.sh azure-keyvault create     # the vault, if it does not exist (AZURE_KEY_VAULT_NAME), and Secrets Officer on it
afon-cli.sh azure-signing create      # the ACR, the EC P-256 key, and the roles below
afon-cli.sh signing-public-key azure  # AZURE_COSIGN_PUBLIC_KEY, the public key of the Key Vault key
afon-cli.sh docker-image --sign --cloud azure
```
`docker-image --sign` and `--verify --signatures` log in to the ACR first, with `az acr login --name <acr>`, so that no
separate login is needed; if that fails they go on, as the registry may already be logged in to.

The roles, none of which the identities of the cluster or the service principal of the app hold, so that **only the
deployer can sign** (and manage the key):
- `Key Vault Crypto Officer`, on the vault, to the deployer: to create, rotate and delete the key. It cannot sign, which
  `Key Vault Crypto User` does, so the deployer holds both.
- `Key Vault Crypto User`, on the key, to the deployer: to sign, and to read the public key. Reader roles of the vault,
  eg `Key Vault Reader`, do not let anyone sign.
- `AcrPush`, on the ACR, to the deployer: to push the mirrored images.
- `AcrPull`, on the ACR, to the kubelet identity of the cluster: the stack grants it when `AZURE_IMAGE_REGISTRY` is an
  ACR, so that the nodes pull from it and Kyverno reads the signatures.

Granting them takes a role-assignment-granting role, as `azure-create` does, see `scripts/azure/roles.md`; a new role may
take a few minutes to apply, and the script retries. The key can only sign and verify, and `azure-signing delete`
soft-deletes it and deletes the ACR, with its images. Kyverno has no role on the Key Vault: it verifies with the public
key alone. To check as another identity: `az login` as it, and `docker-image --sign` fails with a 403 on the key, or
`azure-signing show` reports that the key cannot be read.

###### AWS: the key and the registry

On AWS the KMS key and the ECR repositories are made outside the stack, so that they outlive it, by `aws-signing`, which
is idempotent. Set the properties of `afon-aws.properties` it reads, then run it as the deployer, ie the IAM user or role
that is logged in:
```shell
# AWS_IMAGE_REGISTRY=<account>.dkr.ecr.<region>.amazonaws.com/afon
# AWS_COSIGN_KEY=awskms:///arn:aws:kms:<region>:<account>:alias/afon-image-signing
afon-cli.sh aws-signing create       # the KMS key and its alias, and a repository for each mirrored image
afon-cli.sh signing-public-key aws   # AWS_COSIGN_PUBLIC_KEY, the public key of the KMS key
afon-cli.sh docker-image --sign --cloud aws
```
`docker-image --sign` and `--verify --signatures` log in to the ECR first, with the token of
`aws ecr get-login-password`, so that no separate login is needed; if that fails they go on, as the registry may already
be logged in to.

What `aws-signing create` makes:
- The key is an asymmetric `ECC_NIST_P256` key for signing and verifying, with an alias. Its key policy lets only the
  deployers, the principals that have run it (the role, for an assumed role, not its session), `kms:Sign`, `kms:Verify`,
  `kms:GetPublicKey` and `kms:DescribeKey`. The account can manage the key, but its policy leaves out `kms:Sign` and
  grants, so no other role can sign, whatever its own IAM policy says. Whoever can change the key policy can still give
  itself the right to, as with any key. Run it again as another deployer to add it: `aws-signing show` lists who can
  sign. To remove one, delete it from the `AllowTheDeployerToSign` statement of the key policy, eg in the KMS console.
- A repository for each image that `docker-image --sign` copies, as `docker-image --repositories --cloud aws` lists them,
  ie `<path>/<image>`: tags are immutable, except those of the signatures (`sha256-*.sig`), which cosign appends to, so
  that what was copied and signed cannot be replaced, and untagged images are expired after 14 days.
- The key and the repositories outlive the stack. `aws-signing delete` deletes the repositories, with their images, and
  schedules the deletion of the key in 7 days, until when `aws kms cancel-key-deletion` restores it.

The nodes pull from the ECR with the `AmazonEC2ContainerRegistryReadOnly` policy of their role. Kyverno cannot use the
node role, as the nodes require IMDSv2 with a hop limit of 1, so the stack gives its admission, background and reports
controllers an IRSA role that can only read the repositories under the path of the registry: it has no access to the KMS
key, as Kyverno verifies with the public key alone. The IAM actions the deployer needs are in
[scripts/aws/roles.md](../scripts/aws/roles.md#image-signing-signingsh).

###### GCP: the key and the registry

On GCP the Cloud KMS key and the Artifact Registry repository are made outside the stack, so that they outlive it, by
`gcp-signing`, which is idempotent. Set the properties of `afon-gcp.properties` it reads, then run it as the deployer, ie
the `gcloud` account that is logged in (`gcp-login`), which is also the identity cosign signs with:
```shell
# GCP_IMAGE_REGISTRY=<location>-docker.pkg.dev/<project>/afon/emrys
# GCP_COSIGN_KEY=gcpkms://projects/<project>/locations/<location>/keyRings/afon/cryptoKeys/afon-image-signing
afon-cli.sh gcp-signing create       # the key ring and key, and the Docker repository
afon-cli.sh signing-public-key gcp   # GCP_COSIGN_PUBLIC_KEY, the public key of the Cloud KMS key
afon-cli.sh docker-image --sign --cloud gcp
```
`docker-image --sign` and `--verify --signatures` log in to the registry first, with the token of `gcloud auth
print-access-token`, so that no separate login is needed; if that fails they go on, as the registry may already be logged
in to.

What `gcp-signing create` makes:
- The key is an asymmetric `EC_SIGN_P256_SHA256` key, in a key ring. The deployer is given
  `roles/cloudkms.signerVerifier` on the key alone, not on the key ring or the project, which lets it sign and read the
  public key, and no other account is given it, so no other account can sign. Whoever can change the policy of the key,
  or of what it is in, can still give itself the right to, as with any key. Run it again as another deployer to add it:
  `show` lists who may sign.
- The Docker repository of `GCP_IMAGE_REGISTRY` (Artifact Registry has one repository, and the images are paths in it, so
  unlike ECR there is one to make, not one for each image), where the deployer may write
  (`roles/artifactregistry.writer`) and untagged images are deleted after 14 days, those that a tagged image index refers
  to being kept. Tags are not immutable, as Artifact Registry cannot exempt the `sha256-*.sig` tags that cosign appends
  to.
- The key and the repository outlive the stack. `gcp-signing delete` deletes the repository, with its images, and
  schedules the destruction of the versions of the key, which can be restored for a day. Cloud KMS cannot delete a key or
  a key ring, so they stay, and the next `create` makes a new version.

The nodes pull from the repository with their service account, in the project of the cluster. Kyverno reads the
signatures as the service account of the node too, unless `GCP_WORKLOAD_IDENTITY=true`, which is never inferred from the
registry: the stack then enables Workload Identity on the cluster, and gives the admission, background and reports
controllers of Kyverno a Google service account that can only read the repository (`roles/artifactregistry.reader`), with
no access to the key, as Kyverno verifies with the public key alone. With Workload Identity the pods have no service
account of the node, but that of the Google service account their Kubernetes one is bound to, if any, so it also stops
other pods using the node's. **Changing the flag on an existing cluster** changes its nodes. The roles the deployer needs
are in [scripts/gcp/roles.md](../scripts/gcp/roles.md#image-signing-signingsh).

##### Deploy the mirrored images

With `<CLOUD>_IMAGE_REGISTRY` set, the stacks of the cloud pull the images that are not first-party from the registry,
not from where `docker-images.yaml` has them, so that the signature, which is next to the copy that `--sign` made, is
found next to the image of the pod: `quay.io/keycloak/keycloak:26.6.3@sha256:...` is deployed as
`<registry>/keycloak/keycloak:26.6.3@sha256:...`, the same tag and digest.  It applies to every image the stacks deploy
from the file, the Jobs, the Spark executors and the notebook image that the hub starts as much as the Deployments.  The
path of the copy is that `--sign` gives it, as both use the same rule.

Left where they are:
- the `first-party` images, which are signed where they are;
- the images with no digest, which cannot be copied at a digest or signed (Trino today, as only its tag is used, see its
  `unpinned` reason in the file).  A warning names each when the stack is synthesised, as it is not verified;
- the images that the Helm charts pull and the file does not list (`docker-image --charts` reports them), such as the
  charts' own.

An image that a release adds to `docker-images.yaml`, eg `pomerium`, must be copied and signed before the deploy that
uses it, else its pod stays in `ImagePullBackOff` with `not found` (`MANIFEST_UNKNOWN` on GCP, `NAME_UNKNOWN` on AWS) in
the events of `kubectl describe pod`: run `docker-image --sign --cloud <cloud> <image>`.  On AWS run `aws-signing create`
first, which makes the ECR repository of each new image, and `--sign` cannot.

The registry is the property of the cloud of the stack, so a stack never uses the registry of another cloud.  Without it,
nothing changes.

**Run `docker-image --sign` before deploying with a registry**, as the stack pulls images that must already be in it: a
pod whose image is not there stays in `ImagePullBackOff`.  `docker-image --verify --signatures` checks that every image
is in the registry and signed.

##### Verify the signatures in the cluster

The `Kyverno` component of the full stacks installs [Kyverno](https://kyverno.io) in the `kyverno` namespace, and applies
two `ImageValidatingPolicy`s that check that the images of the pods, the `containers` and the `initContainers`, are
signed with the key of the cloud. Which namespaces are checked, and how, is decided by the label
`afon.emrys.health/verify-images` of the namespace:

| Label | Policy | An image that is not signed | Kyverno down |
|---|---|---|---|
| `audit` | `emrys-verify-images-audit` | is recorded in the policy reports (`kubectl get policyreport -A`), the pod is admitted | pods are admitted (`failurePolicy: Ignore`) |
| `enforce` | `emrys-verify-images-enforce` | the pod is rejected | pods are rejected (`failurePolicy: Fail`), as the image cannot be checked |
| none | | not checked, as for the namespaces of Kyverno and the system | |

The `default` namespace, where the workloads run, is labelled `audit`, so the stacks only audit by default. To enforce in
a namespace, list it in `<CLOUD>_IMAGE_POLICY_ENFORCED_NAMESPACES` (comma-separated, eg `default`) and deploy the stack
again, or relabel it:
```shell
kubectl label namespace default afon.emrys.health/verify-images=enforce --overwrite     # audit -> enforce, one namespace at a time
```
Audit the images of a namespace until the reports have no violations (every image of its pods mirrored and signed, see
`docker-image --sign`) before enforcing it. **Break-glass:** if pods are rejected that must run, remove the label of the
namespace, which stops it being checked, and put it back after:
```shell
kubectl label namespace default afon.emrys.health/verify-images-
```
If Kyverno itself is down, an enforced namespace rejects its pods too, but the namespace of Kyverno is never checked, so
it can recover; to let the pods in meanwhile, remove the label, or delete the policy with
`kubectl delete imagevalidatingpolicies.policies.kyverno.io emrys-verify-images-enforce`.

**Where Kyverno's own images come from.** They are listed in `docker-images.yaml`, pinned by digest, and the component
deploys them at those digests.  With `<CLOUD>_IMAGE_REGISTRY` set, it pulls the copies in that registry, which
`docker-image --sign` makes and signs, so run it before the deployment, and `docker-image --verify --signatures` checks
them.  Without it, they come from the chart's registry, `reg.kyverno.io`, or from `KYVERNO_IMAGE_REGISTRY`.  When the
chart is upgraded, update their tags and digests as the comment in `docker-images.yaml` says.

**If the registry of Kyverno's images is down**, a deployment cannot pull them and rolls back (the Kyverno release is
atomic), and a new Kyverno pod cannot start on a node that has not pulled them.  A cloud with `<CLOUD>_IMAGE_REGISTRY`
does not depend on the public registries to deploy.  Without it, set `KYVERNO_IMAGE_REGISTRY=ghcr.io` in
`afon.properties` (the same images, and for every cloud) and deploy again.  `afon-cli.sh signing-registry` shows the
public registry in use and checks that it responds and has the images, and lists the clouds that pull from their own
registry instead; `afon-cli.sh signing-registry ghcr.io` checks another, to see that it is up before switching to it. The
property sets the chart's `global.image.registry`, which moves **every** image of the chart that is not copied to
`<CLOUD>_IMAGE_REGISTRY`, so the registry must have them all; leave it empty to go back to the chart's own. The signing
acceptance test reads it too, so a run is moved the same way.

##### The public key

`afon-cli.sh signing-public-key <aws|azure|gcp>` sets it for you: it generates a key pair (once, in
`$AFON_HOME/cosign/<cloud>`) unless `<CLOUD>_COSIGN_KEY` is set, in which case it uses that key, and writes the public
key to `<CLOUD>_COSIGN_PUBLIC_KEY` in `afon-<cloud>.properties`, keeping a `.bak` copy, with `--print` only printing the
line.  A generated key has no password unless `COSIGN_PASSWORD` is set, and a key file of `<CLOUD>_COSIGN_KEY` needs its
password in `COSIGN_PASSWORD` (empty if it has none).  It reads the config as text, so it also repairs a config where the
property was written as a PEM with spaces, as it used to be, which the scripts cannot source.

Kyverno verifies with the public key alone, `<CLOUD>_COSIGN_PUBLIC_KEY`, so it needs no access to the key.
`docker-image --public-key` prints it from `<CLOUD>_COSIGN_KEY`, as the line to put in the config, the base64 of the key
(a single word, as the scripts `source` the config files and a PEM, with its spaces, would break them):
```shell
afon-cli.sh docker-image --public-key --cloud aws     # AWS_COSIGN_PUBLIC_KEY=MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE...
```
Without that property Kyverno is installed and no policy is applied. The signatures are not uploaded to a transparency
log, so to verify an image the admission controller only needs to reach **the registry** (and, as always, DNS and the API
server), not the KMS or a log. That is what an egress-restricted TRE must allow it: the acceptance test restricts it to
exactly that with a `NetworkPolicy` and checks that images are still verified (and, without the registry, that they are
not).

##### The signing report

`afon-cli.sh signing-report <aws|azure|gcp>` reads the policy reports that Kyverno writes on the cluster of the full
stack of the cloud, ie that of the kubeconfig written by `<cloud>-update-kube-config tre`, or the one in `KUBECONFIG` if
that is set (it needs `kubectl` and `jq`), and tells which pods the policies checked, whether each passed, and with
`--images`, the images of the pods that failed, with the number of pods: that is what is left to sign. The pods are those
of the namespaces labelled `afon.emrys.health/verify-images`, and Kyverno finds them by scanning the namespace in the
background, so it also reports the pods that were running before the policy, within moments.
```shell
afon-cli.sh signing-report azure                  # the pods checked and their images, in all the namespaces
afon-cli.sh signing-report azure default --images # only the images of the pods in default that failed
afon-cli.sh signing-report azure --json | jq .summary
```
The report splits the pods in two: those whose images all come from the registry of the cloud (`<CLOUD>_IMAGE_REGISTRY`),
which `docker-image` mirrors and signs, so that a failure there is to be fixed; and those with an image not mirrored to
it, such as the charts' own, which are expected to fail until they are mirrored. `--images` lists the images of the pods
that failed in the same two groups.

A pod that failed may have images that are signed: the report is of the pod, not of each image.
The reports of the controllers (Deployments, ReplicaSets...) repeat those of their pods, so they are left out.

The `ephemeralContainers` are not checked yet, and images that no one has signed are reported, such as those of the Helm
charts, until they are mirrored and signed.

Some failures are therefore expected, even when every image of `docker-images.yaml` is signed. A pod fails if any one of
its images is not signed, and the images that the Helm charts pull (kube-prometheus-stack, Loki, Promtail, Tetragon, the
Spark operator, Trino) are not in `docker-images.yaml`, so they are still pulled from their own registries and are not
mirrored or signed. A failing pod also lists its signed images, as the report is of the pod, not of each image. In the
namespaces that are only audited this records the failure and does not stop the pod, so enforce a namespace only once
the images of its pods are signed.

##### Check that a namespace enforces

`afon-cli.sh signing-enforce-check <aws|azure|gcp> <namespace> [<signed image>]` checks that an enforced namespace does
what the table above says, on the cluster of the full stack of the cloud: it creates a pod of an image that no one
signed, which must be rejected by `emrys-verify-images-enforce`, then a pod of an image that is mirrored and signed (one
that passes in the policy reports, unless you give it), which must be admitted, and deletes the pods. It exits 0 only if
both hold. A namespace that does not exist is created enforced and deleted at the end, so a throwaway one can be named;
one that exists must be enforced already, as its label is never changed.
```shell
afon-cli.sh signing-enforce-check aws sigtest     # a throwaway namespace
UNSIGNED_IMAGE=docker.io/library/busybox:1.36 afon-cli.sh signing-enforce-check aws sigtest
```

### Setup AWS full stack

The AWS full stack includes Polaris, Spark (via Spark Connect), and Jupyter (with Guacamole behind Pomerium, which also
exposes `auth.<AWS_JUPYTER_DOMAIN_NAME>` in the Jupyter DNS zone on the same ALB).

```shell
afon-cli.sh manage-stack setup aws-full
```
Steps executed:

1. `check_aws_login` — check that you are logged in to AWS, else fail saying to run `afon-cli.sh aws-login`
2. `delete_stacks_conflicting_with_aws_full` — delete the AWS stacks conflicting with it, ie any existing AWS stack
3. `deploy_aws_full_stack` — deploy AWS full stack
4. `wait_on_emryspolaris` — wait for DNS to propagate
5. `create_all_catalogs_for_cloud_aws` — create all catalogs in AWS Polaris

### Access Polaris and Jupyter

For development purposes, we've registered for `aws` domains `emryspolaris.click` and `emrysjupyter.click`.

Once the AWS full stack is deployed, we can access Polaris and Jupyter via the URLs:
- `https://emryspolaris.click`
- `https://emrysjupyter.click/guacamole`

### Deploy AWS Keycloak only

The AWS Keycloak stack deploys only the Keycloak server, ie the EKS cluster with Keycloak behind its HTTPS ingress
at `OIDC_DOMAIN_NAME`, without Polaris, eg to serve as a standalone OIDC provider, such as for `aws-polaris`, which
runs side by side with it.

```shell
afon-cli.sh manage-stack deploy aws-keycloak
```
Steps: `check_aws_login` → `delete_stacks_conflicting_with_aws_keycloak` → `deploy_aws_keycloak_stack` →
`wait_on_emrysoauth` → `deploy_complete_for_aws_keycloak`

It requires the Keycloak properties (`OIDC_DOMAIN_NAME`, `KEYCLOAK_*`)
and the AWS cluster properties, but none of the `AWS_POLARIS_*` properties.
Once deployed, you can check the OIDC provider is ready with `afon-cli.sh check-oidc <cloud>`.

### Setup AWS Keycloak only

To deploy the AWS Keycloak stack and configure it with the realm, the `POLARIS_ID` client and the users (and their
confidential clients), and the realm's MFA if `AWS_JUPYTER_DOMAIN_NAME` is set.  The Jupyter browser client is not
registered here, but by the setup of the stack that deploys Jupyter, eg `aws-full` (step
`configure_jupyter_client_for_cloud_aws`), so that this stack cannot overwrite it:

```shell
afon-cli.sh manage-stack setup aws-keycloak
```
Steps: `check_aws_login` → `delete_stacks_conflicting_with_aws_keycloak` → `deploy_aws_keycloak_stack` →
`wait_on_emrysoauth` → `configure_oidc_users_for_cloud_aws` → `setup_complete_for_aws_keycloak`

### Setup Azure full stack

```
afon-cli.sh manage-stack setup azure-full
```

**NOTE:** `azure-full` does not fit on the default nodes (3 × `Standard_D2s_v3`), nor on 4 of them: pods such as the
Spark Connect driver stay Pending (`Insufficient cpu`).  Set larger nodes in `afon-azure.properties` first, eg
`AZURE_AKS_NODE_POOL=vmSize:Standard_D4s_v6,nodeCount:2`, and check with `afon-cli.sh kube-estimator azure-full <nodes>`.

**NOTE:** On AWS the EKS nodes are 3 × `r6i.xlarge` by default.  Set others in `afon-aws.properties`, eg
`AWS_EKS_NODE_POOL=instanceType:r6i.2xlarge,nodeCount:3` (`nodeCount` being the nodes in all), and mind the vCPU quota of
the account in the region.

**NOTE:** `azure-full` deploys the network policies, which limit what the notebooks and the Spark master and driver can
resolve to the domains of `whitelist.yaml`.  Its `azure` section, as in the template, lists the Azure names: the OIDC,
Polaris and Jupyter domain names and `${AZURE_STORAGE_ACCOUNT}.blob.core.windows.net`, else Spark fails with
`UnknownHostException: <polaris domain>: Temporary failure in name resolution`.  The policies are replaced when the list
changes, on the next deploy.

`azure-full` has the same components as `aws-full`, including its own KeyCloak, served at `OIDC_DOMAIN_NAME`, which on
Azure must be a domain whose DNS zone is in `AZURE_RESOURCE_GROUP`, like `AZURE_POLARIS_DOMAIN_NAME` and
`AZURE_JUPYTER_DOMAIN_NAME`.  Its network policies need the cluster's Advanced Container Networking Services, which the
stack enables, and its monitoring keeps the logs in the container of the `azure` catalog, using
`AZURE_CONNECTION_STRING`.

### Setup GCP full stack

```
afon-cli.sh manage-stack setup gcp-full
```
Run `gcp-create gcp-full` first: it makes the Gitea bucket and disk, and the HMAC key (see [volumes that outlive the
cluster](cluster.md#volumes-that-outlive-the-cluster)), and the stack fails to plan without the disk.  `gcp-full` has the
same components as `azure-full`, including its own KeyCloak at `OIDC_DOMAIN_NAME`, whose DNS zone must be in
`GCP_PROJECT_ID` like those of `GCP_POLARIS_DOMAIN_NAME` and `GCP_JUPYTER_DOMAIN_NAME`.  The step-by-step is in the [GCP
TRE guide](guides/gcp/tre.md).

**NOTE:** `gcp-full` is unlikely to fit the default nodes (`e2-medium`, one per zone).  Set larger ones in
`afon-gcp.properties` first, eg `GCP_GKE_NODE_POOL=machineType:e2-standard-4,nodeCount:2`, and approximate the capacity
with `ALLOC_CPU=<m of CPU> ALLOC_MEM=<Mi> afon-cli.sh kube-estimator gcp-full <nodes> <machine type>`, giving what a node
has to give to pods, as the estimator only knows Azure sizes and the system pods it counts are those measured on AKS.

**NOTE:** its network policies need the cluster's Dataplane V2 and FQDN network policies, which the stack enables (GKE
has no `CiliumNetworkPolicy`, which AWS and Azure use), and limit what the notebooks and the Spark master and driver can
connect to the domains of `whitelist.yaml`: one `FQDNNetworkPolicy` for each, and an ordinary `NetworkPolicy` for DNS,
the Spark master and, for the driver, the ingress controller.  Unlike on AWS and Azure the DNS lookups themselves are not
filtered, so a name that is not whitelisted cannot be connected to but can be looked up (see [GCP network
policies](guides/gcp/tre.md#network-policies)).  On an existing cluster, enabling FQDN network policies needs
`kubectl rollout restart ds -n kube-system anetd` to take effect.  Loki keeps the monitoring logs in the bucket of the
`gcp` catalog, with `GOOGLE_APPLICATION_CREDENTIALS`.

### Setup Azure Polaris only

```shell
afon-cli.sh manage-stack setup azure-polaris
```
Steps: `check_azure_login` → `delete_stacks_conflicting_with_azure_polaris` → `check_keycloak_answers` →
`deploy_azure_polaris_stack` → `wait_on_polaris_and_keycloak_for_cloud_azure` → `deploy_complete_for_azure_polaris` →
`wait_on_polaris_answering_for_cloud_azure` → `create_all_catalogs_for_cloud_azure`

With `AZURE_WORKLOAD_IDENTITY=true` (a federated credential of the app instead of its secret)
`deploy_azure_polaris_stack` is three steps, as the credential trusts the issuer of the cluster, which exists only once
the cluster is created: `deploy_azure_polaris_cluster` → `ensure_federated_credential_azure_polaris` (gives the app the
credential; **fails fast**, saying why, if the deployer may not change the app registration) →
`deploy_azure_polaris_stack`.  See [the Azure config guide](guides/azure/federated_credential.md).

### Setup GCP Polaris only

```shell
afon-cli.sh manage-stack setup gcp-polaris
```
Steps: `check_gcp_login` → `delete_stacks_conflicting_with_gcp_polaris` → `check_keycloak_answers` →
`deploy_gcp_polaris_stack` → `wait_on_polaris_and_keycloak_for_cloud_gcp` → `deploy_complete_for_gcp_polaris` →
`wait_on_polaris_answering_for_cloud_gcp` → `create_all_catalogs_for_cloud_gcp`

### Setup cross-cloud external catalogs (AWS + Azure)

To deploy AWS and Azure Polaris instances and configure AWS Polaris to federate to Azure Polaris for cross-cloud
querying, run the [flow](#run-a-flow-of-stacks) `cross-cloud-azure`, which sets up both stacks, then runs the scenario
`external-azure` of the AWS stack:

```shell
afon-cli.sh manage-stack run cross-cloud-azure --replace
```

The same, one command at a time, resuming or re-running just the part needed:

```shell
afon-cli.sh manage-stack setup aws-full --replace
afon-cli.sh manage-stack setup azure-polaris --replace
afon-cli.sh manage-stack run aws-full external-azure
```

The scenario starts by checking that the Azure Polaris answers, and fails, saying to set up `azure-polaris`, if it
doesn't.  It then deletes the test table of the `azure` catalog, creates the `azure_external` catalog, and checks that
Spark writes through the AWS Polaris to it.  It runs on any AWS stack with Spark, eg `aws-full` or `aws-snowflake`.

### Resume a failed stack deployment from a specific step

If a deployment fails partway through, you can resume from a specific step, by adding it to the command, e.g.:

```shell
afon-cli.sh manage-stack setup aws-full create_all_catalogs_for_cloud_aws
afon-cli.sh manage-stack run aws-full external-azure create_catalog_azure_external_for_cloud_azure
```

A failed run says which step failed, on the console as well as in the log: `Failed at step <name>`. Resuming from it runs
that step again, and the ones after it, and not the ones before: a deploy that succeeded is not deleted and made again,
which resuming from the start would do. A step that is not one of the stack's is an error, which lists the steps, and not
a run of nothing that succeeds.

### A database that the cluster cannot reach

Before anything that needs a database is deployed, a `database-check-*` Job checks that the cluster can reach it, once per host and
port: the databases of Polaris, Keycloak, Guacamole and Gitea.  If it cannot within 3 minutes, the deployment fails, saying which
database, the address the cluster egresses from, and what to do, typically to allow that address on the database's firewall, with
`db-whitelist` if it is [pinned](cluster.md#egress-ip-aws).  Then [resume](#resume-a-failed-stack-deployment-from-a-specific-step)
from the failed step: running from the start deletes the stack first, which changes an address that is not pinned.

The check is of the network, not of the credentials, so a database that accepts connections only to refuse them, eg by its
`pg_hba.conf`, passes it.

### Teardown a deployed stack

The stack teardown can be done via replacing `deploy` with `delete` in the command, eg:
```shell
afon-cli.sh manage-stack delete aws-full
afon-cli.sh manage-stack delete azure-polaris
afon-cli.sh manage-stack delete gcp-polaris
```

The `delete` action is equivalent to running `tofu destroy` on the appropriate `$AFON_CDKTF` dir: it deletes just the
stack, and `delete <cloud>-all` deletes every stack deployed in the cloud, see [stacks side by
side](#stacks-side-by-side).

### The Afon cdktf dir

The afon-cdk module generates the Terraform plan using the CDK API to manage the cloud environment and delegates it to
tofu to execute it.  The afon-cdk module writes to the cdktf dir, which can be set either via option `--cdktf` in
`afon.sh` or via env variable `AFON_CDKTF`.  It defaults to `$AFON_HOME/cdktf`.

Each stack has its own CDK plan and Terraform state, named by its stack id `<cloud>-<name>`, eg `aws-keycloak`:
the CDK plan is written to `$AFON_CDKTF/stacks/<stack-id>` and the cdktf dir also holds the Terraform state files
`$AFON_CDKTF/terraform.<stack-id>.tfstate`.

Each stack, on every cloud, also has its own kubeconfig `$AFON_CDKTF/kube/<stack-id>.config`, eg
`kube/aws-keycloak.config`, written when its cluster is created and deleted with the stack.  It is the only place the
stack's credentials are written: `~/.kube/config` is neither written nor read by the stacks or by the ops tools (smoke
tests, notebooks).  All the kubectl and helm commands the stack runs, eg the cleanups when it is destroyed, use it via
`KUBECONFIG`, so they only ever act on the stack's own cluster, whichever cluster your current kubectl context points at.
So stacks of different clouds can be deployed and destroyed concurrently.  Give each concurrent run a log file of its
own, see [Concurrent runs](#concurrent-runs).

To reach a stack's cluster with `kubectl` or `helm`, point `KUBECONFIG` at its kubeconfig. It must be that single file: a
list of paths, as `kubectl` accepts, is not supported by the ops tools, which refuse it:

```shell
export KUBECONFIG=$AFON_CDKTF/kube/aws-full.config
kubectl get pods
```

`afon-cli.sh <cloud>-update-kube-config <stack-id|role>` writes it again, eg after the cluster was recreated, and prints
the `export`.  `$AFON_CDKTF/kube/current.config` is a link to the kubeconfig of the stack deployed last, so that
`export KUBECONFIG=$AFON_CDKTF/kube/current.config` reaches it, and it is removed with that stack. It is also the cluster
that the commands that use Kubernetes from your machine (the smoke tests, `afon-cli.sh spark-polaris-smoke`) act on when
neither `KUBECONFIG` nor `--stack` (`AFON_STACK`) is given, which they say on the standard error.  The ops tools act on
the cluster of `KUBECONFIG`, else of the stack given by `AFON_STACK`, eg `AFON_STACK=aws-full`.

#### Concurrent runs

Stacks can be deployed concurrently from the same `AFON_HOME`, as each has its own plan, state and kubeconfig.  All runs
append to `$AFON_HOME/logs/afon.log` unless given a log file name of their own, so that their output is not interleaved:

```shell
afon-cli.sh --logging-file aws-full.log manage-stack create aws-full
afon-cli.sh --logging-file gcp-full.log manage-stack create gcp-full
```

The name is also settable with `AFON_LOGGING_FILE`, and is a file name in `$AFON_HOME/logs`, never a path.  The commands
a run starts log to the run's file.  Anything else the runs share, eg the `cdktf-store` push and pull, is not made safe
by this.

**NOTE:** Before each stack had its own, the stacks of a cloud shared the plan `$AFON_CDKTF/stacks/<cloud>` and state
`$AFON_CDKTF/terraform.<cloud>.tfstate`, where `<cloud>={aws,azure,gcp}`.  A stack still deployed with these is the
legacy stack of its cloud, see [upgrading to per-stack state](#upgrading-to-per-stack-state-one-off).

You can run the tofu commands on a stack via
```shell
afon-cli.sh tofu-{init,plan,apply,destroy,state}
```
`tofu-init` initialises the stack dir, ie creates its `.terraform` dir.  `manage-stack deploy` and `delete` do it
themselves, but these commands do not, so run it before them on a stack dir that lacks it, eg a plan restored with
[cdktf-store](#command-cdktf-store).  Any args after the stack id go to tofu, eg `tofu-init aws-polaris -upgrade`.  Given
a stack id as first arg, eg `afon-cli.sh tofu-plan aws-polaris`, or its role in the cloud as `<cloud>-<role>`, eg
`afon-cli.sh tofu-plan aws-tre` (looked up in `stacks.yaml` by `afon-cli.sh` and `afon.sh` alike), they run in its stack
dir.  Else they run in the dir of the only stack deployed in the cloud given by `--cloud` (default `aws`), ie the stack
dir with a Terraform state, else the only stack dir of the cloud.  **NOTE:** The `ops.Deploy*Main` classes generate the
plan and execute it without needing the `tofu-apply` execution.  You may re-run the `tofu-apply` if needed.

To validate a stack's config without deploying it, eg that the config dir has all the properties the stack needs,
you can synthesise just the CDK plan of a stack, which needs no cloud login:
```shell
afon-cli.sh validate-stack <stack>  # eg azure-polaris or aws-full, run without <stack> to list the stacks
afon-cli.sh manage-stack validate <stack>  # the same, as an action on a stack
```
This fails fast, eg with `Property X not found`, if the config is incomplete.
It overwrites the plan in `$AFON_CDKTF/stacks/<stack-id>` (ie `cdk.tf.json` and `assets`), but not the state file
`$AFON_CDKTF/terraform.<stack-id>.tfstate`, as it doesn't run tofu.  To leave the plan of a running or previous deploy
of the same stack untouched, synthesise into another cdktf dir, eg `--cdktf /tmp/cdktf`.

#### Command cdktf-switch

To support multiple config envs, say a `dev` and a `stg` env, you can use the `cdktf-switch` action:
```shell
afon-cli.sh cdktf-switch -e {dev|stg} # cdktf symlink for <env> 
```
This will create or move the symlink `$AFON_CDKTF` pointing to `$AFON_CDKTF-<env>`.

**NOTE**: If you're using multiple config envs, the cdktf dir must be a symlink and not a dir.  
Create cdktf env dirs `$AFON_CDKTF-<env>` and ensure there is no cdktf dir.   
The cdktf-switch action will remove any existing symlink.

#### Command cdktf-status

To show the status of the current cdktf dir, you can use the `cdktf-status` action:
```shell
afon-cli.sh cdktf-status
```
If found, it will output the content of the file `manifest.json` in the cdktf dir, which can be used to
provide information to the user of the cdktf content.  It will also list the files in the cdktf dir.

#### Command cdktf-store

You can keep snapshots of the tofu state and plans of the cdktf dir in the object storage of a cloud under a tag, and
pull them back by it: AWS S3, Azure Blob Storage or GCP Cloud Storage, chosen with the global
`-c|--cloud <aws|azure|gcp>` of `afon.sh` and `afon-cli.sh` (or `AFON_CLOUD`), which is required, so that it is always
clear which store is used.  Unlike [config-vault](configuration.md#command-config-vault), which keeps the small config
files in the secret store of the cloud, object storage has no size limit that matters, so the state and the plans fit,
however many stacks.  It can be applied to one stack only:
```shell
afon-cli.sh cdktf-store push <tag> -e <env> -c aws                          # stores the state and plans of all the stacks of cdktf-<env>
afon-cli.sh cdktf-store push <tag> aws-keycloak -e <env> -c aws             # stores just those of the stack
afon-cli.sh cdktf-store push <tag> -e <env> -c all                          # stores those of all the stacks in the stores of aws, azure and gcp
afon-cli.sh cdktf-store list -e <env> -c aws                                # lists the snapshots of the env, and their stacks
afon-cli.sh cdktf-store pull <tag> -e <env> -c aws                          # writes the missing files of the snapshot to cdktf-<env>
afon-cli.sh cdktf-store pull <tag> aws-keycloak -e <env> -c aws             # just the files of the stack
afon-cli.sh cdktf-store pull <tag> aws-keycloak -e <env> -c aws --force     # also overwrites the files that differ
afon-cli.sh cdktf-store delete <tag> aws-keycloak -e <env> -c aws           # removes the files of the stack from the snapshot
```
The cloud of the store is the global `-c`/`--cloud` (or `AFON_CLOUD`), and is required.  Only `push` also accepts
`-c all`, which pushes all the stacks to the stores of all three clouds, one after the other (a failure on one does not
stop the others, but the exit status is then 1); then no stack id, `--region`, `--account` nor `--project` is given, as
each cloud uses its config or defaults.  A stack id must be of the cloud given, eg `azure-full` with `-c azure`.  The env
and the cdktf dir are the global ones (`--env`, `--cdktf-env`, `AFON_ENV`, `--cdktf`, `AFON_CDKTF`), else the env that
the `cdktf` symlink points to.  With `afon.sh`, the options of the script go after a `--`.

For each stack, or just the one given, it stores `terraform.<stack-id>.tfstate` and the plan `stacks/<stack-id>/`
(`cdk.tf.json` and `assets`), so that a stack can be destroyed with `tofu-destroy` after a pull on another machine.  It
leaves out `.terraform` and `.terraform.lock.hcl`, which `manage-stack` creates again, or `tofu-init` if you use the
`tofu-*` commands, the kubeconfig `kube/` and the `*.backup` state backups.  The objects are named `<env>/<tag>/<file>`,
eg `dev/v1/terraform.aws-keycloak.tfstate`, so stacks can be pushed to the same tag one at a time.  `<tag>` is free-form
text of letters, digits and `. _ -`.

The store is created on the first `push`, private, encrypted and (on `aws` and `gcp`) versioned, so what a `push --force`
or a `delete` replaced can be recovered from its previous versions:

| | `aws` | `azure` | `gcp` |
|---|---|---|---|
| Store | S3 bucket `afon-cdktf-<account-id>` | container `afon-cdktf` | Cloud Storage bucket `afon-cdktf-<project-id>` |
| Where | `--region` (to create), else the `aws` default | storage account `--account`, else `AZURE_STORAGE_ACCOUNT` (the one of `azure-create`) | `--project`, else `GCP_PROJECT_ID`; `--region`, else `GCP_REGION` (to create) |
| Needs | `aws` CLI | `az` CLI, role Storage Blob Data Contributor | `gcloud` CLI, role Storage Admin |

The bucket names of `aws` and `gcp` are global, hence the account or project in them.  On `azure` the storage account
must already exist, and blob versioning is a setting of the account, which `cdktf-store` leaves as it is.  All need `jq`.

Pushing files that the snapshot already has needs `--force`.  `pull` writes the files that are missing, and stops if any
differ unless given `--force`; **take care when pulling over the state of a deployed stack with `--force`**, as it
replaces what tofu knows of its resources.  Add `--dry-run` to see what would be done.

Before it does anything, `cdktf-store` checks that the CLI is logged in (else it says to run `aws-login`, `azure-login`
or `gcp-login`) and that the user may access the store.  If a call is refused it says which permission is missing, and
what to ask an admin to grant, or to run if you can: `aws` needs `s3:ListBucket` and `s3:GetObject` to read, plus
`s3:PutObject` and `s3:DeleteObject` to write, plus the bucket-creating `s3:CreateBucket`,
`s3:PutBucketPublicAccessBlock`, `s3:PutEncryptionConfiguration` and `s3:PutBucketVersioning` on the first push; `azure`
needs `Storage Blob Data Reader` to read and `Storage Blob Data Contributor` to write or create, on the data of the
storage account, which the subscription roles Owner and Contributor do not include; `gcp` needs
`roles/storage.objectViewer` to read, `roles/storage.objectAdmin` to write and `roles/storage.admin` to create the
bucket.

**NOTE:** the state and the plans hold secrets in plain text (passwords, tokens), so restrict who can read the store.

To keep the store up to date without running the command, set `CDKTF_STORE_ENABLED=true` in `afon.properties` (off when
empty).  Then `manage-stack` stores each stack it deploys, as `cdktf-store push current <stack-id> --force` would, in the
store of the cloud of the stack, and removes it after it deletes the stack, as `cdktf-store delete current <stack-id>`
would:
- The tag is always `current`, so there is one snapshot per env and stack, replaced by each deploy.  On `aws` and `gcp`
  the bucket is versioned, so the earlier ones can be recovered.
- It is pushed after every deploy, **whether or not it succeeds**, as the state of a partly applied stack is what is most
  needed to recover or clean it up.  It is not pushed if the plan failed to synthesise, nor for a stack with no state.
- It is removed only for a stack that had a tofu state on the machine that deletes it.  A delete on a machine without
  one, eg a run that stopped before deploying, leaves what is stored: that is the state of a deployment made elsewhere,
  the only record of what to destroy.
- A failure to push or delete, eg the CLI is not logged in or the permissions are missing, is **only a warning**, saying
  that the stored state is out of date and the command to run by hand: the deploy or the delete keeps its own result.
  Deleting what was never stored also warns.
- It needs the same as the command: the CLI of the cloud logged in with access to the store, which is created on the
  first push, and a cdktf env, ie the `cdktf` symlink of `cdktf-switch` or `--env`.  Without one, it warns.
- Legacy stacks, shared by a whole cloud (`terraform.<cloud>.tfstate`), are not stored.

#### Command logs-store

The log files of a run that is lost with its machine, eg a job of a
[workflow](github_workflows.md#smoke-tests-workflows), are kept in a store of their own, apart from the state of
`cdktf-store`, as they need other access (the job only writes to it, and an admin reads it):
```shell
afon-cli.sh logs-store push <tag> -e <env>    # stores the files *.log of ~/.afon/logs, gzipped, as <env>/<tag>
afon-cli.sh logs-store list -e <env>            # lists the tags of the env, with their files and the time they were stored
afon-cli.sh logs-store pull <tag> -e <env>    # writes the logs of the tag, unzipped, to ~/.afon/logs/<tag>
afon-cli.sh logs-store delete <tag> -e <env>  # removes the logs of the tag (on aws and gcp the earlier versions of the files can be recovered)
```
The store is the S3 bucket `afon-logs-<account-id>`, the Azure container `afon-logs` of the storage account
`AZURE_STORAGE_ACCOUNT` (`--account`), or the Cloud Storage bucket `afon-logs-<project-id>` (`--project`), created on the
first `push`, private, encrypted and (on `aws` and `gcp`) versioned.  The tag is letters, digits and `. _ -`: the
workflows use the run id and attempt, eg `42483427579-1`.  The env is the global one, as for `cdktf-store`, and so is the
cloud, `-c`/`--cloud` (or `AFON_CLOUD`), else `aws`, which the command says.  Both commands share the code of the cloud,
`scripts/store/object-store-source.sh`.

## Stack teardown 

The stack can be brought down using tofu, which will use the locally stored tfstate.
```shell
afon-cli.sh tofu-destroy
```

## Recovery

If things go astray, you may leave the stack in an unstable state. Use `<cloud>-cluster-cleanup` to delete what a stack
left in the cloud, when `tofu destroy` cannot, eg after its state was lost:

```shell
afon-cli.sh aws-cluster-cleanup <stack-id>  # eg aws-keycloak; also azure-cluster-cleanup and gcp-cluster-cleanup
```
It deletes, itself and in one run, the resources of that stack by their names, in dependency order, waiting for each
deletion (the cluster, its load balancers, NAT gateway and Elastic IP, its network and what it created in the cloud's
identity service), and skips what is already gone, so it can be run again.  It refuses a stack whose tofu state still has
resources, as that stack is deployed and `tofu destroy` deletes it: add `--force` after the stack to clean it up all the
same, in which case it moves the tofu state aside once it is done (to `terraform.<stack-id>.tfstate.cleaned-<timestamp>`,
with its backup), as the state lists resources that are gone.  It never deletes the Azure resource group.  It keeps
Gitea's disk, but on Azure removes its lock, which the next deploy makes again.  On GCP it deletes the service account of
the stack's Kyverno, and no other.  On AWS it deletes the policy that snapshots the disk, but not the snapshots.

It also deletes the DNS records of the domain names that the stack holds, and no others, eg only that of the OIDC domain
name for `azure-keycloak`.  Stacks that deploy the same component hold the same domain name, so do not clean up one while
another of them is running.

### Interrupting a tofu run

Ctrl-C stops the whole run: there is no resuming it, though the same command can be run again.  If tofu is running, it is
interrupted and given `TOFU_STOP_TIMEOUT` (in `afon.properties`, `5m` by default) to save what it has created to its
state, after which it is killed, and resources may then be missing from the state.  Wait for it: no step runs after it,
and nothing is retried or deleted.  Closing the terminal instead of using Ctrl-C can stop tofu before it saves its state.

When an `apply` stops, the run says what the tofu state has of the cluster (recorded, marked as tainted, not recorded
though being created, or not there) and that the stack must be deleted, with `manage-stack delete <stack-id>`.  This is
what the state records, not what the cloud reports.

The three clouds differ in what is in the state after Ctrl-C while the cluster is being created, as it is the tofu
provider of each that decides:

- **AWS**: the EKS cluster is in the state, with the network and the IAM role created before it, so `manage-stack delete`
  removes them all.
- **Azure**: the AKS cluster is **not** in the state, and Azure carries on creating it, so `manage-stack delete` alone
  leaves it in the cloud.  Wait for it to be created and delete it, with the `az aks delete` command that the warning
  gives, before deleting the stack.
- **GCP**: the GKE cluster is in the state, marked as tainted, with the network, subnet, router and NAT, so
  `manage-stack delete` removes them all.  Tofu also prints `Error: execution halted` for what it gave up on.  A delete
  may be refused while GCP is still creating the cluster: run it again once `gcloud container clusters describe` shows
  that it has finished.

A resource still being created when tofu stops may therefore not be in the state.  After an interrupted `apply`, a
warning names the resources that it started to create and that the state does not have, and, for a cluster, network or
identity that the plan names, the `az`, `aws` or `gcloud` command that deletes it.  Once they are created, delete them in
the cloud with these and run `manage-stack delete <stack-id>`, or delete all that the stack has in the cloud with
`<cloud>-cluster-cleanup <stack-id> --force`, which also deletes what hangs from a VPC or an IAM role, for which no
command is given.

### The delete checks that nothing is left before it deletes the state

`manage-stack delete` (and the delete that `deploy` and `setup` do with `--replace`) runs `tofu destroy`, then **checks
the tofu state itself** before deleting it and the stack dir. It reads the state file and lists the resources that it
still has as deployed. Only the resources that outlive the stack are allowed to remain, ie the Gitea volume (see [Volumes
that outlive the cluster](cluster.md#volumes-that-outlive-the-cluster)); data sources are not counted.

- **Nothing left:** the state and the stack dir are deleted.  Tofu's own `terraform.<stack-id>.tfstate.backup`, the state
  as it was before the last `tofu` run that changed it, is left, until the next such run overwrites it.
- **Resources left, or the state cannot be read:** the delete fails, naming up to 15 of the resources, and **keeps the
  state and the stack dir**. Run the delete again. If the same resources are still there, look at why, in the stack dir
  (`$AFON_CDKTF/stacks/<stack-id>`):

```shell
tofu state list     # what the state still has
tofu destroy        # try again, and read what stops it
tofu state rm '<address>'   # only for a resource you know is gone from the cloud
```

The check is there because `tofu destroy` can finish successfully without having destroyed what is in the state, eg after
it was interrupted or when it reports `0 destroyed`. Deleting the state then leaves the stack running in the cloud with
nothing to destroy it, which costs money, and deploying the stack again fails with `already exists` (an EKS cluster, a
VPC, an IAM role). The state is checked, not what tofu says.

The state check cannot help if the state had already lost the resources before the delete, eg after a delete that was
interrupted and run again on a cluster left in the `Failed` state by an upgrade, a `tofu state rm`, or deleting the state
file by hand. So the delete **also looks in the cloud**.

#### The delete and the deploy look in the cloud for what is left

After the state check, the delete looks, with the CLI of the cloud (`az`, `aws` or `gcloud`), for the resources of the
stack that are still there, by the names in the plan in its stack dir (`cdk.tf.json`):

| Cloud | What it looks for |
|-------|-------------------|
| Azure | the AKS cluster, the virtual network and the managed identity, in the resource group of the plan |
| AWS   | the EKS cluster, the NAT gateway and the VPC, by name, in the region of the plan, and the IAM roles |
| GCP   | the GKE cluster, the VPC network and the service accounts, in the project of the plan |

If any is found, the delete fails, naming them, and **keeps the state and the stack dir**. Delete them in the cloud, or
run the delete again if they are still being deleted. It only reports: it does not delete them. The volume that outlives
the stack is not looked for, so it never counts as left.

The deploy does the same before the first apply of a stack that has nothing in its tofu state (none, or an empty one), so
that leftovers fail it early, naming them, instead of with `already exists` part way through the apply. A stack with
resources in its state is not checked: tofu knows them.

Nothing is reported if it cannot be told: the plan is missing, a name in it is computed by tofu, or the CLI is not
installed or not logged in.

### AWS

The AWS components of each stack are named from its cluster name `<stack>-<CLUSTER_NAME>`, where `<stack>` is the stack
id without the cloud, eg `keycloak-emrys-cluster` for stack `aws-keycloak`: its EKS cluster, its VPC
`cdktf-eks-vpc-<cluster-name>`, its subnets, its IAM roles and so on.  The AWS scripts acting on a stack are given the
stack, either by its id, eg `aws-full`, or by its role in the cloud in `stacks.yaml`, ie `identity`, `data` or `tre`,
which `afon-cli.sh` and `afon.sh` resolve to the stack and its cluster name, eg:
```shell
afon-cli.sh aws-cluster identity             # is the EKS cluster up?
afon-cli.sh aws-update-kube-config tre       # point kubectl at the EKS cluster
```
Checking Polaris or KeyCloak needs no stack, as only one of the stacks serving each runs at a time: it is found by its
EKS cluster among the stacks that deploy it, which `afon-cli.sh` and `afon.sh` take from `stacks.yaml`, unless given, eg
`aws-polaris tre` or `aws-keycloak identity`:
```shell
afon-cli.sh aws-polaris                      # is Polaris serving?
afon-cli.sh aws-keycloak                     # is KeyCloak serving?
```
They check each layer in turn, one line each: the login, the stack's VPC and EKS cluster, its pod and ingress, then real
HTTPS requests, anonymously and as the Polaris admin (`POLARIS_ID`).  For KeyCloak these are its master realm, which
shows it serving, its realm `polaris`, which shows it set up, and a token for the Polaris admin.  The stacks serving
KeyCloak are those that deploy it, which the stacks with their own KeyCloak do not if `AWS_KEYCLOAK_EXTERNAL=true`.  The
IAM role names are limited to 64 chars, so `CLUSTER_NAME` must be short enough for
`AmazonEKSLoadBalancerControllerRole<stack>-<CLUSTER_NAME>`, which a stack checks when it is synthesised.

**NOTE:** Before each stack had its own cluster name, the components were named from `CLUSTER_NAME` alone.

To check the AWS VPC has been destroyed:

```shell
afon-cli.sh aws-vpcs             # the VPCs of every stack of this env, same as: afon-cli-scripts.sh aws/vpcs.sh
afon-cli.sh aws-vpcs <stack-id|role>  # the VPC of the stack, by its id or its role, eg identity
```

And if all else fails, login to the [AWS VPC
Console](https://eu-west-2.console.aws.amazon.com/vpcconsole/home?region=eu-west-2#vpcs:)


### Azure

The Azure components of each stack are named from its id, like the AWS ones: its AKS cluster is `<stack>-<CLUSTER_NAME>`,
where `<stack>` is the stack id without the cloud, eg `keycloak-emrys-cluster` for stack `azure-keycloak`, and its
network and identity `<stack>-<CLUSTER_NAME>-aks-vnet` and `<stack>-<CLUSTER_NAME>-aks-identity`. So the Azure scripts
acting on a stack are given the stack, by its id or its role (`identity`, `data` or `tre`), as on AWS, eg:
```shell
afon-cli.sh azure-cluster identity             # is the AKS cluster up?
afon-cli.sh azure-update-kube-config tre       # point kubectl at the AKS cluster
```
Checking Polaris or KeyCloak needs no stack either, as only one of the stacks serving each runs at a time: it is found by
its AKS cluster in `AZURE_RESOURCE_GROUP` among the stacks that deploy it, unless given, eg `azure-polaris tre` or
`azure-keycloak identity`:
```shell
afon-cli.sh azure-polaris                    # is Polaris serving?
afon-cli.sh azure-keycloak                   # is KeyCloak serving?
```
They check the same layers as on AWS.  The stacks serving KeyCloak are those that deploy it, which the stacks with their
own KeyCloak do not if `AZURE_KEYCLOAK_EXTERNAL=true`. Polaris is called through a port-forward to its pod, unless
`POLARIS_ACCESS=https`, see [reaching Polaris from the setup steps](cluster.md#reaching-polaris-from-the-setup-steps).

#### Estimating the capacity of the cluster

A pod is placed on a node by its CPU and memory *requests*, so one that no node has the requests left for stays Pending
(`FailedScheduling: ... Insufficient cpu`) until the Helm release it belongs to times out, although the cluster is
mostly idle.  Before deploying, estimate whether a stack fits on the nodes, from its synthesised plan and the requests
of its pods and Helm charts, eg with the nodes configured by `AZURE_AKS_NODE_POOL`:
```shell
afon-cli.sh validate-stack azure-full
afon-cli.sh kube-estimator azure-full 4 Standard_D2s_v3
```
It lists the pods by what they request, where each would be placed, and which would stay Pending, in which case it
exits 1.  It also lists the pods that request nothing, which the scheduler counts as free although they use CPU and
memory, so a stack that fits is still tighter than it looks.  `ALLOC_CPU` and `ALLOC_MEM` (m and Mi) give the allocatable
resources of a node of a size it doesn't know.

When the Azure resource group is stuck:

```shell
az group delete --name afon_resource_group_aks --yes --no-wait
```

### GCP

The GKE cluster of a GCP stack is named `<stack-type>-<CLUSTER_NAME>`, eg `polaris-<CLUSTER_NAME>`, as on AWS and Azure,
so that `gcp-keycloak` and `gcp-polaris` run side by side.  **NOTE:** a `gcp-polaris` deployed before the stacks were
named so has a cluster, VPC, subnet and router named `<CLUSTER_NAME>` alone, which a deploy of the new code replaces:
delete it with the previous version first.  The scripts acting on a stack are given it by its id or its role (`identity`
or `data`), eg:
```shell
afon-cli.sh gcp-update-kube-config data        # point kubectl at the GKE cluster
afon-cli.sh gcp-polaris                        # is Polaris serving?
afon-cli.sh gcp-keycloak                       # is KeyCloak serving?
afon-cli.sh gcp-create identity                # create the env (buckets, service accounts) for the stack
```
`gcp-create` needs the stack, as what it creates depends on it; `dns-create-zones gcp <stack>` creates the DNS zones of
the domain names the stack serves, and `gcp-issue-cert` issues the certs of every configured domain name
(`GCP_POLARIS_DOMAIN_NAME`, `GCP_JUPYTER_DOMAIN_NAME` and `auth.<GCP_JUPYTER_DOMAIN_NAME>`, and `OIDC_DOMAIN_NAME`).
`gcp-update-kube-config` needs `gke-gcloud-auth-plugin` for kubectl to reach the cluster, and warns if it is missing:
install it with `afon-cli.sh local-setup -c gcp`.

## Summary of deployment commands

```shell
# Any stack: <action>={delete|deploy|setup}, <stack-id>=<cloud>-<name>, eg aws-keycloak
afon-cli.sh manage-stack <action> <stack-id>

# AWS full stack (Keycloak + Polaris + Spark + Jupyter)
afon-cli.sh manage-stack deploy aws-full

# AWS Keycloak (standalone)
afon-cli.sh manage-stack deploy aws-keycloak

# Azure Polaris (standalone)
afon-cli.sh manage-stack deploy azure-polaris

# GCP Keycloak (standalone)
afon-cli.sh manage-stack deploy gcp-keycloak

# GCP Polaris (standalone)
afon-cli.sh manage-stack deploy gcp-polaris

# Cross-cloud external catalogs (AWS + Azure federation): the flow sets up both stacks, then runs the scenario
afon-cli.sh manage-stack run cross-cloud-azure

# Any flow, ie a named list of actions and scenarios: lists the flows without a name
afon-cli.sh manage-stack run [<flow>]

# Snowflake: the flow sets up the stack, then runs a scenario, ie one of reading-aws, reading-azure, reading-gcp, writing-azure
afon-cli.sh manage-stack run snowflake-reading-gcp
afon-cli.sh manage-stack run snowflake-writing-azure
# or, with the stack set up, the reading scenarios in a row
afon-cli.sh manage-stack run snowflake-reading-all
```

## Deployment checklist

- [ ] **Domain names** purchased via your domain registrar, one per cloud (e.g. `polaris.yourdomain.com`)
- [ ] **DNS zones** created in each target cloud (`dns-create-zones`) and delegated to (`dns-delegate` for a subdomain,
  or for a domain registered with Route 53 with `--route53`, else the nameservers at your domain registrar), see [DNS
  configuration](dns_config.md)
- [ ] **SSL certificates** requested and validated (ACM for AWS, Let's Encrypt for others)
- [ ] **External Postgres database** provisioned for Polaris, KeyCloak and Guacamole. Note that this lives outside Afon
  and is your responsibility to provision.
- [ ] **OIDC provider** configured OIDC provider for Jupyter access
- [ ] **Cloud IAM roles** created via `scripts/<cloud>/create.sh`
- [ ] **Storage buckets** created (primary, external, and forbidden for each cloud)
- [ ] **Configuration** properties and users values populated in `config` dir
- [ ] **Kubernetes cluster** creation permissions confirmed
