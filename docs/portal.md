# Portal

The portal is a web application that allow a frontend view of the deployer/admin tasks.  
As first slice it coordinates the [project stacks](./projects.md) of a project.

## Criteria

- A standalone web app.
- Built by Maven, as a single `afon-portal` module.

## Recommended stack

| Area        | Choice                               | Why                                                |
|-------------|--------------------------------------|----------------------------------------------------|
| Backend     | Java 17, Spring Boot 4.x, Spring MVC | Matches the repo, and 4.x still supports Java 17   |
| Frontend    | TypeScript, React, Vite              | Large ecosystem, fast build                        |
| UI and data | Mantine, TanStack Query              | Ready-made tables, forms and steppers              |
| API types   | springdoc, `openapi-typescript`      | TypeScript types are generated from the Java API   |
| Live logs   | Server-sent events                   | One-way streaming is all that is needed            |
| Job history | Files under `~/.afon/portal`         | No database to run                                 |
| Tests       | JUnit, Vitest, Playwright            | Backend, frontend, and end to end                  |

### Frontend alternatives

| Option              | For                                           | Against                                              |
|---------------------|-----------------------------------------------|------------------------------------------------------|
| React, TypeScript   | Largest ecosystem, clear API boundary         | A second language and toolchain (Node)               |
| Angular, TypeScript | More built in, a good choice if already known | Heavier to learn otherwise                           |

## Architecture

```
browser (React)
   |  REST + server-sent events
afon-portal (Spring Boot, on the deployer's machine)
   |-- reads:  afon-config, afon-project  (in process)
   |-- writes: afon-cli.sh ...            (one child process per run)
```

### Operations run as child processes

The portal should run operations through `afon-cli.sh`, not call the `afon-ops` classes. The ops code is built to be a
command line:

- `ConfigUtils.useStack` sets a JVM-wide system property, so two runs in one JVM would interfere.
- The `*Main` classes call `System.exit`.
- `ProcessExecutor` already isolates the commands of a project stack this way.

Reading is different: project stack definitions and plans can be read in process, with `FileProjectStackProvider` and
`ProjectStackPlan`.

What can be reused:

- `manage-project-stack` has `validate`, `plan`, `--dry-run`, `--from` and `--until`.
- `AFON_FAILED_STEP_FILE` names the step that failed, so the portal can offer to resume from it.

### Coordinating project stacks

The portal shows the identity, the Data Providers and the TRE of a project as a dependency graph, with the state of each.
It allows one run at a time per project stack, and locks the shared identity project stack while it changes.

## Module layout

```
afon-portal/
  pom.xml
  src/main/java/        Spring Boot backend
  src/main/resources/
  src/main/frontend/    package.json, ts sources
  src/test/java/        tests of the backend
  src/test/frontend/    tests of the ts sources, run by Vitest
  src/test/e2e/         tests from a browser, run by Playwright
```

- The module is in a `portal` Maven profile, as `afon-cli` is in `cli`.
- `frontend-maven-plugin` downloads a pinned Node, runs `npm ci` and the Vite build, and puts the output in `static/` of
  the jar.

```shell
./afon.sh -bp portal
```

## Security

The portal acts with the deployer's cloud credentials, so:

- it binds to `127.0.0.1` only, requires a token made at each launch, and checks the `Host` header (and, once it changes anything, must also guard against cross-site requests);
- it does not at first depend on Keycloak to sign in, as it may be what brings Keycloak up;
- cloud logins stay with the CLI, and the portal shows whether the deployer is logged in.

## Open decisions

1. **Local portal** The portal assumes local. A portal hosted for a team needs authentication, stored cloud
   credentials and audit, which is a bigger design.
2. **Managed project stacks** Data Providers are typiclly separate organisations, so each portal manages only the project stacks it has files for.
3. **Installed CLI** The portal is driven by an installed `afon-cli.sh`, as it needs to execute its commands.

## Risks to prove first

- **Structured output:** `plan` prints text, so the portal must call the `afon-project` classes, or the command needs a
  `--json` option.

## First slice

The `afon-portal` module shows the status of the projects and of their project stacks, and for each project stack its
links to its services (JupyterHub and Gitea for a TRE, Polaris for a Data Provider, Keycloak for an identity), what it needs and
is used by, its `project.yaml`, readable in tabs (overview, identity, data, members, deployment) and as YAML, the
commands that configure it and bring it up and down, what to look at before running them (it is not configured, its
`project.yaml` changed since it was, or it shares an egress IP or a domain with another), how its last `up`, `down` or
`nightly` ended, as recorded in `<home>/logs/<project-stack>.last-run`, and its log, which is read again every few
seconds while open, and can be searched or narrowed to its warnings and errors. The last run says how long it took, and
gives the command to resume with after a stage failed. A run of `manage-project-stack` logs to
`<home>/logs/<project-stack>.log`, unless given a log file with `--logging-file`; the log shows runs of the
`afon-cli.sh` built with this, not earlier ones, which are in `afon.log`. Its Afon Dirs button shows where the
config, the synthesised stacks (`~/.afon/cdktf/stacks`) and the project stacks are, and the list of what is in them.
It only reads: the deployer runs the commands in a terminal.

The lists of project stacks and of non-project stacks are folded until their headings are opened.

Below them it lists the non-project stacks, those that `manage-stack` deploys, of one env at a time,
`~/.afon/cdktf-<env>`, or of `~/.afon/cdktf` where envs are not used. A selected one has the commands that validate, set
up, deploy and delete it, and links to its services (JupyterHub, Gitea, Polaris, Keycloak) at the domains that the
config of its env names, told by the name of the stack, so a stack defined under another name has none. Here as for
project stacks, Gitea is linked only with `GITEA_ACCESS=oidc`, which only a project stack can have. A stack is listed
once it has a tofu state, or the backup that a delete leaves. The Env box starts at the env switched to, which it marks
as current, and shows the stacks of another when it is chosen. A command for another env switches to it with `--env`.

Selecting one also shows its last `setup`, `deploy` or `delete`, as recorded in `<cdktf-dir>/<stack-id>.last-run`, with
the command to resume with after a step failed, and its log, `<home>/logs/<stack-id>.log`, unless given a log file with
`--logging-file`. The envs share the log. Only runs of `manage-stack` built with this are recorded: not scenarios or
flows. A stack whose run failed before it had a tofu state is listed too. Deleting `<cloud>-all` shows as the last run
of each stack of the cloud, and logs to `<cloud>-all.log`.

The CLI Help button says where the `afon-cli.sh` that the commands name is (`AFON_CLI_DIR`), and
shows what `afon-cli.sh` prints for `-h`, of `manage-project-stack` to start with, and of the command
chosen from a searchable list of those that have help, or the general usage. This is the one thing that the portal
runs, so it runs only those, with `-h` and nothing else. The list is in `Help.java`, which a test holds to the `help/`
docs of `afon-ops` and to what `AfonCliApplication` says prints its own help. The `afon-cli.sh` that is run should be
built with that: an older one may run a command that is asked for its help.

The status is what the tofu states in `~/.afon/cdktf-<project-stack>` record; the clouds are not asked. It is `up`,
`down`, `partly up`, `incomplete` (a resource is tainted), `in progress` (the state is locked) or `unknown` (it cannot be
read). What the `create` stage makes, and the registration, have no state and are not counted. A project is its TRE with
the identity and Data Providers that it needs: it is `down` while its TRE is, and `up` only when all of them are.

```shell
mvn -Pportal -pl afon-portal -am package
```

```shell
java -jar afon-portal/target/afon-portal-1.0-SNAPSHOT.jar
```

To package it, `mvn -Pportal,distribution package` makes `afon-distribution/target/afon-<version>-portal.zip`. Unzipped
anywhere, it needs only Java 17:

```shell
unzip afon-<version>-portal.zip -d <portal-dir>
<portal-dir>/afon-portal.sh
```

`afon-portal.sh [start|stop|status]` runs the portal in the background, one per afon home, and defaults to `start`, which
opens the sign in link in the default browser (not with `--no-open`). `status` says whether it is running, with its sign
in link, exiting with 3 if it is not. It takes `--home`, `--port` and `--theme`; `--help` lists its options. What the
portal writes to the console is in `<home>/logs/afon-portal.out`, and its pid in `<home>/portal/afon-portal.pid`.

A build also exports the jar and `afon-portal.sh` to `AFON_PORTAL_DIR`, else to `~/.afon/portal` (or to
`-Dafon.portal.dir=<dir>`, and not at all with `-P-export`), to run outside of the build:

```shell
export AFON_PORTAL_DIR=$HOME/.afon/portal
PATH=$AFON_PORTAL_DIR:$PATH
afon-portal.sh
```

Or build and run it in one go, with the `run` profile, until stopped with Ctrl+C, and opens the
sign in link in the default browser (not with `-Dafon.portal.open=false`):

```shell
mvn -Pportal,run,nt -pl afon-portal -am verify
```

It runs at the `verify` phase; `-Dafon.portal.phase=<phase>` picks another, from `process-test-classes` on, and
`-Dafon.portal.args="--server.port=8475"` passes it arguments, eg any of the properties below.

It prints a sign in link, `http://127.0.0.1:8470/login?token=...`, with a token made at that launch.

| Property            | What it is                     | Default                    |
|---------------------|--------------------------------|----------------------------|
| `afon.portal.home`  | the Afon home                  | `~/.afon`, or `AFON_HOME`  |
| `afon.portal.cli`   | the launcher the commands name  | `afon-cli.sh` in `AFON_CLI_DIR`, or in `<home>/cli`  |
| `afon.portal.theme` | the [theme](./theme.md)         | `AFON_THEME`, or `emrys-afon` |
| `afon.portal.token` | a fixed sign in token          | a new one at each launch   |

To work on the frontend with hot reload, run the portal, then `npm run dev` in `afon-portal/src/main/frontend`, and open
the sign in link with port 5173 in place of 8470.

### End to end tests

The tests in `afon-portal/src/test/e2e` use [Playwright](https://playwright.dev) to drive the packaged jar from Chromium, Firefox and
WebKit, the engine of Safari.
They start it over a temporary Afon home, with a script standing in for `afon-cli.sh`, so they need no cloud, cluster or
`~/.afon`. A test fails too if the page logs an error, or asks for anything that is not on the machine.

```shell
mvn -Pportal,e2e -pl afon-portal -am verify
```

The `e2e` profile is opt-in, as it downloads Playwright and its browsers, and is skipped by `nt`. Once packaged, and
with those installed, the tests also run by themselves, in `afon-portal/src/test/e2e`:

```shell
npm ci
```

```shell
npm run browsers
```

```shell
npm test
```

To run them in one browser only, name it:

```shell
npm test -- --project=chromium
```

The [portal-e2e](../.github/workflows/portal-e2e.yml) workflow runs them, with the unit tests, on pull requests and
pushes to `main` that change the portal or a module that it needs. It keeps the traces of the tests that fail.

### Frontend dependencies

The frontend's dependencies are declared in `afon-portal/src/main/frontend/package.json`, and `package-lock.json`,
beside it, records the exact version and checksum of each, including those that they depend on.

- **Commit the lock file**, never ignore it: the Maven build runs `npm ci`, which fails without it, and installs only
  what it records, so that two builds of a commit use the same code. `node_modules/` is what is ignored.
- **To change a dependency**, run `npm install --save-exact <package>@<version>` in that dir, and commit both files.
- **On a merge conflict** in the lock file, do not merge it by hand: resolve `package.json`, then run `npm install`,
  which brings the lock file into line with it.
- **Install scripts** of dependencies do not run, unless `allowScripts` in `package.json` approves them. `fsevents`,
  which Vite uses on macOS and which comes already built, is denied, so that npm does not warn of it.

**TODO:** running the commands from the portal, resuming from a failed step and job history, the
dependency graph, cloud login status, and the Mantine, TanStack Query and generated API types of the [recommended stack](#recommended-stack).

