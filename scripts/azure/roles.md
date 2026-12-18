# Roles and permissions required to create and deploy to Azure env

## The model

We have different kinds of identity, with different principals:

- **Deployer**:
  - a human or CI identity, whoever is logged in via `az login` when a script runs.
  - It may be a user, a service principal or a managed identity, eg that of a pipeline.  The principal type of the role
    assignments it receives is left for Azure to resolve from the object id, not fixed to a user.
  - `tofu apply` logs which it is, eg `Deploying to Azure as servicePrincipal <app id>`, read from `az account show`.
  - Creates resources and creates role assignments.
- **Operational identities**: 
  - multi-tenant app's service principal (`APP_SP_ID`) 
  - AKS's own `aks-identity`. 

**NOTE**: Operational identities are the **target** of a role assignment, should never be able to create one. 
`rbac.sh` checks if this is not the case in `warn_if_operational_identity_can_manage_roles`.

## Entra ID - one-time app bootstrap (`create-admin.sh`, admin only)

Frequently, access to Entra ID will be denied by admin, so we have a one-time app bootstrap, where the 
admin can mint `APP_ID`/`APP_SP_ID`/`APP_SECRET` for a new Azure env. 

Once these values are set as `AZURE_APP_ID`/`AZURE_SP_ID`/`AZURE_APP_SECRET` in `secret-azure.properties`,
`create.sh` can run as non-admin (ie `AS_ADMIN=false`).
If the app registration has a federated credential instead of a secret, there is no `APP_SECRET`: set `AZURE_WORKLOAD_IDENTITY=true` instead,
see `docs/guides/azure/federated_credential.md`.

Roles required for the admin part:

- **Application Owner**
  - tenant-wide - required to run:
    - `az ad app create`
    - `az ad sp create`
    - `az ad app credential reset`
    
No standing tenant-wide role needed for the **deployer**.

## Env creation/teardown (`create.sh` / `destroy.sh`)

Roles required for the **deployer**:

- **App registration role** on the app (`AZURE_WORKLOAD_IDENTITY=true` only)
  - given by the admin with `azure-identity-admin grant [--deployer <deployer>]`; lets the deploy give the app the federated credential of each new cluster (`azure-identity true`) without going back to the admin: a deployer
    without it makes the setup fail fast after the cluster is created.  It makes the deployer an admin of that one app only.
    For a service principal it also needs `Application.ReadWrite.OwnedBy` of Microsoft Graph.  See `docs/guides/azure/federated_credential.md`.
- **Contributor**
  - subscription scope - required specifically for registering the resource providers below
    (`Microsoft.Resources/subscriptions/providers/register/action` has no resource-group
    equivalent)
  - resource provider registrations
  - resource group scope - resource group / DNS zone / storage account create and delete
- **A role-assignment-granting role**
  - One of **Owner|User Access Administrator|Role Based Access Control Administrator**
  - Configurable via `AZURE_GRANT_ROLES` in `afon-azure.properties` (defaults to any of the 3 roles).
    Narrow to **User Access Administrator** if the partner prefers a least-privilege (possibly PIM-eligible) grant. 
  - Used by the **deployer** to create/delete the two role assignments below on `APP_SP_ID` - never held by `APP_SP_ID` itself.

Roles granted **to the app's service principal** (`APP_SP_ID`), by the **deployer**:

- **Storage Blob Delegator** - the storage account
- **Storage Blob Data Contributor** - the storage containers

Role granted **to the deployer itself**, by the **deployer** (`create.sh`):

- **Storage Blob Data Contributor** - the storage account, so that the deployer can create the containers with its login and use the cdktf store
  (`cdktf-store`), which keeps the state in a container of the account.  The roles of the subscription (Owner, Contributor) do not include the blob data
  permissions, so without it the store is refused with a message that names this role.  Skipped if the deployer already has it; a new role may take a
  few minutes to apply.  This is the role-assignment-granting role of the deployer at work, as above.
- **User Access Administrator** - the resource group, for the stacks with Git, so that the deploy can lock Gitea's disk
  (`Microsoft.Authorization/locks/*`, which Contributor and Role Based Access Control Administrator do not include).  Skipped if the deployer
  already holds Owner or User Access Administrator there or above; a new role may take a few minutes to apply, and the deployer must log in again.

## Deployment of AKS cluster (`tofu apply`)

Roles required for the **deployer**:

- **Contributor**
  - resource group scope - covers every resource it creates (`aks-identity`, VNet,
    NSG, subnet, the AKS cluster itself) and the credential read.
- **A role-assignment-granting role**
  - One of roles, as above for the Env creation/teardown, used to create two more role assignments, and one for each of `AZURE_CLUSTER_ADMINS`
    (see below):
  - **Network Contributor** → `aks-identity` (subnet scope)
  - **Azure Kubernetes Service RBAC Cluster Admin** → the deployer itself (cluster scope), whether a user, a service
    principal or a managed identity ([#324](https://github.com/emrys-health/afon/issues/324))

### Other cluster admins

`AZURE_CLUSTER_ADMINS` in `afon-azure.properties` lists who else can use the cluster with `kubectl`, so that a colleague who picks up a handover is not refused: users,
groups or service principals, separated by commas, each by user principal name, email, display name, client id or object id.  The stack gives each **Azure Kubernetes
Service RBAC Cluster Admin** on the cluster, at its next deploy, as it does the deployer, by object id: a name is turned into one with the `az` login of the deployer, as
`identity-admin.sh` does, so the login must be allowed to read the directory (`az ad user show`, `az ad group list`, `az ad sp show`); an object id is not looked up.
A name of none, or of more than one user or group, stops the deployment, and says what to give.  A role assignment takes some minutes to apply.  Do not list the
deployer itself: it has the role already, and a second assignment is refused.  The commands `<cloud>-update-kube-config` prints for a user without access do the same by hand.

## Image signing (`signing.sh`)

`azure-signing create` makes, outside the stack, the ACR of `AZURE_IMAGE_REGISTRY` and the EC P-256 key of `AZURE_COSIGN_KEY` in its Key Vault, which
must exist.  Roles required for the **deployer**:

- **Contributor** at resource group scope: create the ACR.
- **A role-assignment-granting role**, as above, to create:
  - **Key Vault Crypto Officer** → the deployer (vault scope), to create, rotate and delete the key; it cannot sign, so the deployer holds it together with the role below
  - **Key Vault Crypto User** → the deployer (key scope): the only role that signs, no other identity is given it.  Signs, verifies and reads the public key
  - **AcrPush** → the deployer (ACR scope), to push the images that `docker-image --sign` mirrors
- The deploy of the stack (`tofu apply`) creates **AcrPull** → the kubelet identity of the cluster (ACR scope), if `AZURE_IMAGE_REGISTRY` is an ACR, so
  that the nodes pull the images and Kyverno reads their signatures.  Kyverno has no role on the Key Vault.

## TLS certs issuance (`issue-cert.sh`)

TLS certs can be issued and stored in Key Vault by `issue-cert.sh`.

### Storing the certs

Roles required to store the certs (either by the **deployer** or by the admin):

- **Contributor** at resource group scope is needed, create or show a Key Vault.
- **Key Vault Secrets Officer** (`Microsoft.KeyVault/vaults/secrets/*`) - required for every
  issuer path. `store_cert()` always writes the final crt+key as two named secrets via `az
  keyvault secret set`, regardless of which issuer produced them.
- **Key Vault Certificates Officer** (`certificates/*`, `certificatecas/*`,
  `certificatecontacts/write`) - only needed *additionally* for the `digicert`/`globalsign`
  issuer path (`issue_via_keyvault_ca`), which registers a CA issuer and requests the cert
  through Key Vault's own CA integration. Not needed for the `acme` path, and does **not** cover
  reading secrets.

`issue-cert.sh` issues the cert of each domain name that is configured, ie not blank, of `AZURE_POLARIS_DOMAIN_NAME`,
`AZURE_JUPYTER_DOMAIN_NAME` and `OIDC_DOMAIN_NAME`, and each of the stacks that deploy them restores its own.
For `acme` the DNS zone of each domain name must be in the resource group.

For each domain name, the two secrets stored for the TLS cert are:
```shell
KEBAB_DOMAIN_NAME="${DOMAIN_NAME//./-}"
AZURE_TLS_CRT_NAME="${KEBAB_DOMAIN_NAME}-tls-crt"
AZURE_TLS_KEY_NAME="${KEBAB_DOMAIN_NAME}-tls-key"
```

### DNS validation (`acme` only)

Role granted **to the app's service principal** (`APP_SP_ID`), by the **deployer**:

- **DNS Zone Contributor** - DNS zone scope, of each domain name.
  Needed by `acme.sh`'s `dns_azure` hook to create/delete the `_acme-challenge` TXT record that
  proves domain ownership to Let's Encrypt. Not needed by `digicert`/`globalsign` - validation
  happens through the CA's own integration with Key Vault instead, never touching Azure DNS.

**NOTE on envs using a condition-restricted `User Access Administrator`**: 
the ABAC condition only allows assigning whatever roles were explicitly listed when it was set up. 
If `DNS Zone Contributor`'s role ID isn't in that list, `az role assignment create` fails with
`AuthorizationFailed ... has an authorization with ABAC condition that is not fulfilled`, even
though the deployer holds `User Access Administrator` and the grant otherwise looks fine - a
distinct error from a plain `Forbidden`. Ask the admin to add **DNS Zone Contributor** role ID
to the condition, alongside the storage/AKS role IDs already there.

### Restoring the certs

If admin does not allow `write` access to the Key Vault, `issue-cert.sh`
can be run by the admin instead, and the app only needs runtime read access to the cert it stored.

Role required for the **deployer** to restore the certs:

- **Key Vault Secrets User** (`secrets/getSecret`, `secrets/readMetadata`) - to be held by the
  deployer since deploy-time restore step runs as a `local-exec` Terraform provisioner 
  under the deployer's own `az login` session, calling `az keyvault secret show` directly.

**NOTE:** Deployment works even without Key Vault - cert-manager just falls back to issuing via
Let's Encrypt if property `AZURE_KEY_VAULT_NAME` is not set in `secret-azure.properties`. The problem is
the limit of weekly issuances of Let's Encrypt.

## Config reference

| Property | Set where | Purpose |
|---|---|---|
| `AZURE_GRANT_ROLES` | `afon-azure.properties`, read by `rbac.sh` | Which role(s) count as "can manage role assignments". Optional, defaults to the three built-ins. |
| `AZURE_AKS_NODE_POOL` | `afon-azure.properties`, read by `AzureCloudProvider` | AKS system node pool overrides (`vmSize`, `nodeCount`), comma-separated, eg `vmSize:Standard_D4s_v6,nodeCount:2`. Optional, defaults to `Standard_D2s_v3`/`3`, but `azure-full` needs larger nodes, eg `vmSize:Standard_D4s_v6,nodeCount:2`. |
