import { chmodSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';

/** The files of an Afon home, by their paths in it. */
export type Files = Record<string, string>;

/** A tofu state that records one resource, so that its stack is up. */
export const UP = JSON.stringify({ resources: [{ mode: 'managed', type: 'aws_eks_cluster', name: 'cluster', instances: [{}] }] });

const identity = `
projectStack: {id: idp, role: identity, cloud: aws}
`;

const dataProvider = `
projectStack: {id: lon, role: data, cloud: aws}
identity: {projectStack: idp, issuerUrl: "https://idp.example.org/realms/polaris", acr: mfa, audience: provider-lon}
catalogs: [cvd]
`;

const tre = (id: string, identityStack: string) => `
projectStack: {id: ${id}, cloud: aws}
identity: {projectStack: ${identityStack}, issuerUrl: "https://idp.example.org/realms/polaris", acr: mfa}
dataProviders:
  defined:
    - {id: ext, catalogUri: "https://ext.example.org/api/catalog", catalogName: cvd, audience: polaris, bucket: cvd-data}
  named:
    - {projectStack: lon, catalogs: [cvd]}
members: [alice@example.org]
stacks:
  create: {auditBucket: ${id}-audit}
`;

/**
 * An identity that is up, a Data Provider that is down, a TRE that needs both, one that names an identity with no file, and a file that is not valid.
 * None of them is configured.  The config has only what naming the catalogs of a Data Provider needs.
 */
export const PROJECT_STACKS: Files = {
  'config/afon.properties': 'ENV_NAME=dev\n',
  'config/afon-aws.properties': 'AWS_ACCOUNT_ID=000000000000\nAWS_POLARIS_DOMAIN_NAME=polaris.example.org\n',
  'projects/idp/project.yaml': identity,
  'cdktf-idp/terraform.aws-keycloak.tfstate': UP,
  'projects/lon/project.yaml': dataProvider,
  'projects/cvd/project.yaml': tre('cvd', 'idp'),
  'projects/orphan/project.yaml': tre('orphan', 'gone'),
  'projects/broken/project.yaml': 'projectStack: {}\n',
};

/** Stands in for afon-cli.sh, which the portal runs only for help: it records what it is asked, beside it, in calls.log. */
const FAKE_CLI = `#!/bin/sh
echo "$*" >> "$(dirname "$0")/calls.log"
echo "Help of the fake cli for: $*"
`;

/** Makes an Afon home in a temporary dir, with the files and a fake cli. */
export function makeHome(files: Files) {
  const home = mkdtempSync(join(tmpdir(), 'afon-portal-e2e-'));
  for (const [path, content] of Object.entries({ ...files, 'cli/afon-cli.sh': FAKE_CLI })) {
    const file = join(home, path);
    mkdirSync(dirname(file), { recursive: true });
    writeFileSync(file, content);
  }
  const cli = join(home, 'cli', 'afon-cli.sh');
  chmodSync(cli, 0o755);
  return { home, cli, remove: () => rmSync(home, { recursive: true, force: true }) };
}
