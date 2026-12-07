#!/usr/bin/env bash
#
# Runs a regression suite of the ops.smoke tests against the deployed stacks, optionally setting them up first.
#
# usage: scripts/smoke/test.sh [--cli] [--env|-e <env>] [--setup <stacks> [--teardown]] [--suite|-s <file>]
#                                      [--tests|-t <tests>] [--logging-console|-lc <level>] [--logging-file|-lf <file-name>] [--progress|-p <seconds>]
#                                      [--list|-l] [--help|-h] [<cloud>]
#   <cloud>   the cloud of the full stack to run the tests against, aws, azure or gcp (default: aws), ie <cloud>-full.  The
#             kubectl context is set to the cluster of that stack, with the afon command '<cloud>-update-kube-config
#             tre', and the tests are run with TRE_CLOUD=<cloud>, as the cloud of the stack hosting the TRE.
#   --cli     runs the afon commands with afon-cli.sh, rather than afon.sh: that of the cli distribution in
#             $AFON_CLI_DIR, if set, else in $AFON_HOME/cli.  Implied when the script runs from a cli distribution,
#             eg as $AFON_CLI_DIR/scripts/smoke/test.sh, which, being independent of the source tree, has
#             no afon.sh: the default afon-cli.sh is then that of the distribution.  Each command <command> <args>
#             is run as 'afon-cli.sh <command> <args>', or else as './afon.sh -a <command> -- <args>'.
#   --env     the afon env, selecting both the config and cdktf envs, as for './afon.sh --env <env>':
#             $AFON_HOME/config-<env> and $AFON_HOME/cdktf-<env> are symlinked to $AFON_HOME/config and
#             $AFON_HOME/cdktf.  Exported as AFON_ENV, so that every afon command uses it.
#   --setup   the comma-separated stacks to set up, ie deploy and configure, before the tests, in order, eg
#             aws-full,azure-polaris,gcp-polaris, each with the afon command 'manage-stack setup <stack>'.  The tests
#             are not run if a setup fails.  Each stack is set up logging to the file <stack-id>.log in $AFON_HOME/logs,
#             whatever --logging-file says.  The stacks, including one whose setup failed, are left up, the commands
#             deleting them being printed on exit, unless --teardown is given.
#   --teardown
#             tears down the set up stacks on exit, logging to the <stack-id>.log of their setup, in reverse order, each with the afon command
#             'manage-stack delete <stack>', whether the tests passed or failed, or a setup failed.  Never done if
#             the script is interrupted, eg with Ctrl-C, which may stop a setup part way: the commands deleting the
#             stacks are printed instead.
#   --suite   the CSV file of the tests (default: scripts/smoke/tests-full.csv, or, in project mode, ie when the config names a smoke member, SMOKE_MEMBER, that of a project's
#             TRE, scripts/smoke/tests-project.csv)
#   --tests   the comma-separated names of the tests to run (default: all), as listed by --list
#   --logging-console
#             the logging console level of every afon command, one of OFF|DEBUG|INFO|WARN|ERROR (default: that of
#             afon.sh, INFO, or of afon-cli.sh, OFF).  Exported as AFON_LOGGING_CONSOLE, which it overrides.
#   --logging-file
#             the name of the afon log file in $AFON_HOME/logs, never a path, of the tests and of the commands they run
#             (default: <cloud>-full.log, the log of the stack they run against).  Exported as AFON_LOGGING_FILE, which it
#             overrides.  The stacks set up are not affected, see --setup.
#   --progress
#             the seconds between the lines "=== Still <doing>, <time> elapsed" that say that a long step, ie the setup or the
#             teardown of a stack, or a test, is still running, since its output may be none (default: 60; 0 for none).
#   --list    lists the tests and exits
#
# The tests are read from the suite file, run in its order.  Its first line is the header 'name|command|args', and
# each other line a test: its name, its afon command, eg network-smoke for the ops class NetworkSmokeMain, and the
# command's args, if any, separated by spaces.
# With afon.sh, the commands are checked against the afon-ops *Main
# classes of the source tree when the suite file is read, as afon.sh exits zero on an unknown command.
# With --cli, afon-cli.sh resolves them, failing a test whose command is unknown.
# Fields are separated by '|', so that args may contain commas.  <cloud> in the args is replaced by the cloud of the stack
# tested, eg 'notebooks|smoke-notebook|<cloud>'. Blank lines and lines starting with '#' are ignored.
#
# Each test is run as an afon command, and passes if it exits zero.  All the tests are run, even if some fail.
# Their logging goes to the afon log file, $AFON_HOME/logs/<cloud>-full.log (or the --logging-file), and to the console as set by
# --logging-console.  The script exits non-zero if any test fails.  The results of each run, ie its settings, the
# times and outcomes of its stack setups, tests and teardowns, and its summary, are also written, without any
# logging, to $AFON_HOME/smoke/tests/results-<stack-id>-<yyyymmdd-hhmmss>.txt.
#
# The tests run against the full stack's cluster of the <cloud>: the Spark Connect tests read the catalogs of the
# clouds through its Spark Connect server.  After any setups, the current kubectl context is set to the full stack
# cluster of the env, that of --env, if given, else that of the current config, with the afon command
# '<cloud>-update-kube-config tre', ie the stack with the role tre, and left so.  The stacks are tested as deployed:
# eg the network smoke test, which checks that Polaris cannot be reached from outside of the cluster, only passes if
# the deploy restricted its ingress, ie with AWS_POLARIS_ALLOWED_CIDRS, AZURE_POLARIS_ALLOWED_CIDRS or GCP_POLARIS_ALLOWED_CIDRS set.  The suite
# changes nothing in the cluster: it only checks, before the tests, that the ingress is restricted, and if it is not,
# warns that the network smoke test is expected to fail, and prints the kubectl commands that restrict it for the cloud:
# the configured CIDRs plus the cluster's own addresses, ie its egress IP on AWS, or its outbound IP and pod CIDR on
# Azure, or its pod range, node subnet and pinned egress IP on GCP, with the ingress controller keeping the callers' IPs
# on Azure and GCP.  The machine running the tests must not be among the CIDRs, else the call to Polaris from outside of
# the cluster gets through.
# The env vars of afon.sh and afon-cli.sh apply, eg AFON_HOME, AFON_ENV or AFON_LOGGING_CONSOLE.
#
# As switching env re-points the shared $AFON_HOME symlinks, and the current context of the shared ~/.kube/config,
# do not run another afon or kubectl command on a different env or cluster while the suite runs.

set -euo pipefail

SCRIPT_FILE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
AFON_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DEFAULT_SUITE_FILE="$AFON_ROOT/scripts/smoke/tests-full.csv"
OPS_JAVA_DIR="$AFON_ROOT/afon-ops/src/main/java/health/emrys/afon/ops"
# the generator of the *Main classes of the script commands, eg smoke-notebook for SmokeNotebookMain, which are not in the source tree
SCRIPT_MAINS_FILE="$AFON_ROOT/afon-ops/src/main/codegen/GenerateScriptMains.java"
# The dir of the results files, one per run, eg results-<stack-id>-<yyyymmdd-hhmmss>.txt.
RESULTS_DIR="${AFON_HOME:-$HOME/.afon}/smoke/tests"
# Turns off the Maven loggers of afon.sh reporting a test's non-zero exit, as the exec plugin's stack trace and
# Maven's failure summary, the test's own output being what tells why it failed.
QUIET_MAVEN_OPTS="-Dorg.slf4j.simpleLogger.log.org.codehaus.mojo.exec=off -Dorg.slf4j.simpleLogger.log.org.apache.maven.cli.MavenCli=off"
# The script's own messages are coloured as logback's %highlight colours the levels (see logback.xml): the
# banners as INFO, the warnings as WARN and the errors, and the failed tests, as ERROR, each stream only if it is
# a terminal.  The passed tests are in green, which logback has no level for.
INFO_COLOR=
SUCCESS_COLOR=
RESET_COLOR=
if [ -t 1 ]; then
  INFO_COLOR=$(printf '\033[34m')
  SUCCESS_COLOR=$(printf '\033[32m')
  RESET_COLOR=$(printf '\033[0;39m')
fi
STDERR_WARN_COLOR=
STDERR_ERROR_COLOR=
STDERR_RESET_COLOR=
if [ -t 2 ]; then
  STDERR_WARN_COLOR=$(printf '\033[31m')
  STDERR_ERROR_COLOR=$(printf '\033[1;31m')
  STDERR_RESET_COLOR=$(printf '\033[0;39m')
fi

# Prints the banner "=== <args>", in logback's INFO colour if the output is a terminal.
banner() {
  echo "${INFO_COLOR}=== $*${RESET_COLOR}"
}

# Prints the banner "=== <args>" of a success, eg a passed test, in green if the output is a terminal.
success() {
  echo "${SUCCESS_COLOR}=== $*${RESET_COLOR}"
}

# Prints the warning "WARNING: <args>" to stderr, in logback's WARN colour if stderr is a terminal.
warning() {
  echo "${STDERR_WARN_COLOR}WARNING: $*${STDERR_RESET_COLOR}" >&2
}

# Prints the error "ERROR: <args>" to stderr, in logback's ERROR colour if stderr is a terminal: an error either
# stops the script or fails a test, while the script carries on as before after a warning.
error() {
  echo "${STDERR_ERROR_COLOR}ERROR: $*${STDERR_RESET_COLOR}" >&2
}

# Starts the results file of this run, RESULTS_FILE, with the run's settings.  It holds the results of the run, as
# record writes them, without the logging of the commands, which the console may also show, eg with
# --logging-console INFO.
start_results() {
  mkdir -p "$RESULTS_DIR"
  RESULTS_FILE="$RESULTS_DIR/results-$CLOUD-full-$(date +%Y%m%d-%H%M%S).txt"
  {
    echo "Regression suite run of $(date '+%Y-%m-%d %H:%M:%S')"
    echo "env: $(current_env)"
    echo "cloud: $CLOUD (stack $CLOUD-full)"
    echo "suite: $SUITE_FILE"
    echo "tests: ${SELECTED:-all}"
    echo "stacks set up: ${SETUP:-none}${TEARDOWN:+, then torn down}"
    echo "polaris ingress: as deployed"
    if [ -n "$CLI" ]; then
      echo "commands run with: $(cli_script)"
    else
      echo "commands run with: $AFON_ROOT/afon.sh"
    fi
    echo
  } > "$RESULTS_FILE"
}

# Prints the time elapsed since $1, a value of SECONDS, in whole seconds, as mm:ss, eg 17:01, or as hh:mm:ss, eg
# 01:17:01, from an hour.
elapsed_since() {
  local elapsed=$((SECONDS - $1))
  if [ $elapsed -ge 3600 ]; then
    printf '%02d:' $((elapsed / 3600))
  fi
  printf '%02d:%02d' $((elapsed % 3600 / 60)) $((elapsed % 60))
}

# Runs the command, and every PROGRESS seconds says that $1, eg "setting up stack aws-full", is still being done and for how long,
# so that a step that prints nothing for minutes, as a deploy does when the console logging is off, is not taken for a hang.
# Returns the exit value of the command.
with_progress() {
  local what="$1" start=$SECONDS ticker=0 status
  shift
  if [ "$PROGRESS" -gt 0 ]; then
    (
      sleeper=
      # on TERM, stops the sleep too, so that none is left holding the output open
      trap '[ -z "$sleeper" ] || kill "$sleeper" 2> /dev/null; exit 0' TERM
      while true; do
        sleep "$PROGRESS" &
        sleeper=$!
        wait "$sleeper" || true
        banner "Still $what, $(elapsed_since $start) elapsed"
      done
    ) &
    ticker=$!
  fi
  "$@" && status=0 || status=$?
  if [ "$ticker" -ne 0 ]; then
    kill "$ticker" 2> /dev/null || true
    wait "$ticker" 2> /dev/null || true
  fi
  return $status
}

# Records and prints the time the whole run took, from the start of the script, including any setup and teardown:
# as completed, or else as interrupted, given $1.  Then prints the results file, last, so it is easy to find.
finish_run() {
  local outcome="completed in"
  if [ -n "${1:-}" ]; then
    outcome="interrupted after"
  fi
  record "regression suite $outcome $(elapsed_since 0)"
  banner "Regression suite $outcome $(elapsed_since 0)"
  banner "Results in $RESULTS_FILE"
}

# Appends the result $* to the results file, once started.
record() {
  if [ -n "$RESULTS_FILE" ]; then
    echo "$*" >> "$RESULTS_FILE"
  fi
}

# Prints the afon log file, which logback.xml writes to in afon home.
afon_log_file() {
  echo "${AFON_HOME:-$HOME/.afon}/logs/${AFON_LOGGING_FILE:-afon.log}"
}

# Whether the script runs from a cli distribution, ie its parent dir has afon-cli.sh, but no afon.sh, as the
# distribution is independent of the source tree.
from_cli_distribution() {
  [ -x "$AFON_ROOT/afon-cli.sh" ] && [ ! -e "$AFON_ROOT/afon.sh" ]
}

# Prints the afon-cli.sh that --cli runs: that of the cli distribution in AFON_CLI_DIR, if set, else that of the
# distribution the script runs from, if any, else that in $AFON_HOME/cli.
cli_script() {
  local default_dir="${AFON_HOME:-$HOME/.afon}/cli"
  if from_cli_distribution; then
    default_dir="$AFON_ROOT"
  fi
  echo "${AFON_CLI_DIR:-$default_dir}/afon-cli.sh"
}

# Sets AFON_COMMAND to the command line running the afon command $1, eg manage-stack, with the args $2...: with
# afon-cli.sh given --cli, else with afon.sh, quietly, any args following '--', so that afon.sh passes them all on
# to the command.  The one place building it, so that what run_afon runs is what afon_command_line prints.
afon_command() {
  local command="$1"
  shift
  if [ -n "$CLI" ]; then
    AFON_COMMAND=("$(cli_script)" "$command" "$@")
  else
    # TRE_CLOUD, the cloud of the stack hosting the TRE, is that of the tests, whatever the config says
    AFON_COMMAND=("$AFON_ROOT/afon.sh" -q -a "$command" -ee "TRE_CLOUD=$CLOUD")
    if [ $# -gt 0 ]; then
      AFON_COMMAND+=(-- "$@")
    fi
  fi
}

# Runs the afon command $1 with the args $2..., as afon_command builds it.
run_afon() {
  afon_command "$@"
  "${AFON_COMMAND[@]}"
}

# Prints the command line running the afon command $1 with the args $2..., as run_afon runs it, for the user.
afon_command_line() {
  afon_command "$@"
  echo "${AFON_COMMAND[*]}"
}

# Whether $1 is an afon ops command of the source tree, ie the kebab-case name of an afon-ops *Main class, eg
# network-smoke for NetworkSmokeMain, as afon.sh resolves it, case-insensitively.  Checked up front with afon.sh,
# as it exits zero on an unknown command, but not with afon-cli.sh, which resolves the commands in its JVM,
# independently of the source tree, failing on an unknown one.
is_ops_command() {
  local class
  class=$(echo "$1" | awk -F- '{ for (i = 1; i <= NF; i++) printf "%s", toupper(substr($i, 1, 1)) substr($i, 2) }')
  [ -n "$(find "$OPS_JAVA_DIR" -iname "${class}Main.java" -not -path '*/ops/scripts/*' 2>/dev/null | head -1)" ] \
    || grep -q "\"${class}Main\"" "$SCRIPT_MAINS_FILE" 2>/dev/null
}

usage() {
  sed -n '3,/^$/p' "$SCRIPT_FILE" | sed '$d; s/^# \{0,1\}//'
}

# Reads the tests of the suite file $1 into TESTS, as its "<name>|<command>|<args>" lines, exiting if there are
# none, or if any has no name or command, or, with afon.sh, an unknown command.
load_tests() {
  local suite_file="$1"
  if [ ! -f "$suite_file" ]; then
    error "Missing tests file $suite_file"
    exit 1
  fi
  TESTS=()
  local line number=0 header=
  while IFS= read -r line || [ -n "$line" ]; do
    number=$((number + 1))
    line=$(echo "$line" | tr -d '\r')
    case "$line" in
      ''|'#'*) continue ;;
    esac
    if [ -z "$header" ]; then
      header="$line"
      continue
    fi
    if [ -z "$(test_field "$line" 1)" ] || [ -z "$(test_field "$line" 2)" ]; then
      error "No name or command in line $number of $suite_file: $line"
      exit 1
    fi
    if [ -z "$CLI" ] && ! is_ops_command "$(test_field "$line" 2)"; then
      error "Unknown command in line $number of $suite_file, with no afon-ops *Main class: $line"
      exit 1
    fi
    TESTS+=("$line")
  done < "$suite_file"
  if [ ${#TESTS[@]} -eq 0 ]; then
    error "No tests in $suite_file"
    exit 1
  fi
}

# Prints field $2 of test $1, 1 being its name, 2 its command and 3 its args.
test_field() {
  if [ "$2" -eq 3 ]; then
    echo "$1" | cut -d'|' -f3-
  else
    echo "$1" | cut -d'|' -f"$2"
  fi
}

list_tests() {
  local test_line
  for test_line in "${TESTS[@]}"; do
    printf '%-20s %s %s\n' "$(test_field "$test_line" 1)" "$(test_field "$test_line" 2)" "$(test_field "$test_line" 3)"
  done
}

test_names() {
  local test_line
  for test_line in "${TESTS[@]}"; do
    test_field "$test_line" 1
  done
}

# Exits if option $1 has no value $2.
require_value() {
  if [ -z "$2" ]; then
    error "Option $1 requires a value"
    usage >&2; exit 1
  fi
}

# Whether test $1 is among the selected tests, all being selected if none are.
is_selected() {
  [ -z "$SELECTED" ] || [[ ",$SELECTED," == *",$1,"* ]]
}

# Exits if any of the comma-separated tests $1 is unknown.
validate_tests() {
  local name
  for name in ${1//,/ }; do
    if ! test_names | grep -x "$name" >/dev/null; then
      error "Unknown test: $name.  The tests are:"
      list_tests >&2
      exit 1
    fi
  done
}

# Selects the env $1, if given, for every afon command, exiting if it has no config dir.
use_env() {
  if [ -z "$1" ]; then
    return
  fi
  AFON_HOME="${AFON_HOME:-$HOME/.afon}"
  if [ ! -d "$AFON_HOME/config-$1" ]; then
    error "Unknown env: $1 (no config dir $AFON_HOME/config-$1)"
    exit 1
  fi
  echo "Using env $1"
  export AFON_ENV="$1"
}

# Prints the env the afon commands run in: that of AFON_ENV, which use_env exports given --env, else that of the
# current config, ie the env of the config-<env> dir $AFON_HOME/config links to, if any.
current_env() {
  local config_dir
  if [ -n "${AFON_ENV:-}" ]; then
    echo "$AFON_ENV"
    return
  fi
  config_dir=${AFON_CONFIG_DIR:-$(readlink "${AFON_HOME:-$HOME/.afon}/config" 2>/dev/null || true)}
  case "$(basename "$config_dir")" in
    config-*) basename "$config_dir" | sed 's/^config-//' ;;
    *) echo "of the current config" ;;
  esac
}

# Points KUBECONFIG, which kubectl and the tests run act through, at the kubeconfig of the full stack cluster of the $CLOUD
# of the current env, exiting if it fails.  The default ~/.kube/config is neither written nor read.
update_kube_config() {
  banner "Pointing KUBECONFIG at the $CLOUD full stack cluster of env $(current_env)"
  local output kube_config
  output=$(mktemp)
  if ! run_afon "$CLOUD-update-kube-config" tre | tee "$output"; then
    rm -f "$output"
    error "Failed to get the kubeconfig for env $(current_env): not running the tests"
    error "If the $CLOUD-full stack is not deployed, ie its cluster does not exist, deploy it first, eg by adding '--setup $CLOUD-full' to the arguments"
    exit 1
  fi
  kube_config=$(sed -n 's/^kubeconfig of .*: export KUBECONFIG=//p' "$output" | tail -1)
  rm -f "$output"
  if [ -z "$kube_config" ] || [ ! -s "$kube_config" ]; then
    error "No kubeconfig for env $(current_env): not running the tests"
    exit 1
  fi
  export KUBECONFIG="$kube_config"
}

# The reading of the Polaris ingress, and the CIDRs to restrict it to, shared with kube/polaris-whitelist.sh
source "$AFON_ROOT/scripts/kube/polaris-whitelist-source.sh"

# Whether a selected test of the suite is the network smoke test, which is what needs the Polaris ingress restricted.
runs_network_smoke() {
  local test_line
  for test_line in "${TESTS[@]}"; do
    if [ "$(test_field "$test_line" 2)" = "network-smoke" ] && is_selected "$(test_field "$test_line" 1)"; then
      return 0
    fi
  done
  return 1
}

# Checks, without changing the cluster, that the Polaris ingress of the current kubectl context is restricted, as the
# network smoke test, which checks that Polaris cannot be reached from outside of the cluster, needs.  If it is not,
# warns that the test is expected to fail, and prints the commands that restrict the ingress, for the user to run.  The
# tests run either way.
check_polaris_ingress() {
  local context annotation state controller policy cidrs
  context=$(kubectl config current-context)
  annotation=$(polaris_annotation)
  state=$(ingress_annotation "$annotation" "$context")
  case "$state" in
    missing)
      warning "no Polaris ingress in kubectl context $context: the network smoke test is expected to fail"
      record "Polaris ingress: none found"
      return 0 ;;
    present:?*)
      # The count, not the ranges: the output and the results of a run on GitHub are public.
      banner "The Polaris ingress is restricted to $(awk -F, '{ print NF }' <<< "${state#present:}") address ranges"
      record "Polaris ingress restricted to $(awk -F, '{ print NF }' <<< "${state#present:}") address ranges"
      if ingress_controller_in_cluster; then
        controller=$(controller_service "$context")
        policy=
        if [ -n "$controller" ]; then
          policy=$(kubectl --context "$context" get "$controller" -n ingress-nginx \
                     -o jsonpath='{.spec.externalTrafficPolicy}' 2>/dev/null || true)
        fi
        if [ "$policy" != "Local" ]; then
          warning "the ingress controller does not keep the callers' IPs (externalTrafficPolicy '${policy:-unknown}'," \
                  "not Local): its restriction is not effective, so the network smoke test is expected to fail"
          echo "Set it with:"
          echo "  KUBECONFIG=$KUBECONFIG kubectl --context $context patch ${controller:-<the ingress-nginx controller service>}" \
               "-n ingress-nginx --type merge -p '{\"spec\":{\"externalTrafficPolicy\":\"Local\"}}'"
        fi
      fi
      return 0 ;;
  esac
  warning "the Polaris ingress is not restricted ($annotation is not set):"$'\n'"the network smoke test, which checks that" \
          "Polaris cannot be reached from outside of the cluster, is expected to fail"
  record "Polaris ingress: not restricted"
  cidrs=$(restriction_cidrs)
  echo "To restrict it, redeploy with $(echo "$CLOUD" | tr '[:lower:]' '[:upper:]')_POLARIS_ALLOWED_CIDRS set to the callers to admit (which must not include this machine)"
  echo "or restrict the live ingress, until the next deploy, with:"
  if [ -n "$cidrs" ]; then
    print_restrict_commands "$context" "$cidrs"
  fi
  echo "or, with the same CIDRs: afon-cli.sh kube-polaris-whitelist $CLOUD set"
}

# Whether the ingress controller, nginx, runs in the cluster, as on Azure and GCP, rather than being the AWS ALB, outside of it: its
# service must then keep the callers' IPs, with externalTrafficPolicy Local, for the restriction of the ingress to apply to them.
ingress_controller_in_cluster() {
  [ "$CLOUD" = "azure" ] || [ "$CLOUD" = "gcp" ]
}

# Prints the name of the log file of the stack $1, <stack-id>.log, that its setup and its teardown, which needs a setup,
# both log to.
stack_log_name() {
  echo "$1.log"
}

# Helm releases are atomic: when one times out, because its pods crash-loop, Helm uninstalls it, and the pods, with their logs, are gone before
# the diagnostics of the failed setup can read them.  So, while a stack is set up, this snapshots the logs, current and previous, and the
# description of every pod that has restarted, in the directory $2, one file per pod, each snapshot replacing the last, so that the last words of
# a pod that crashes are kept.  Runs until killed, every $CRASH_WATCH_SECONDS (30).  Best effort: nothing it does fails the setup.
watch_crashing_pods() {
  local stack="$1" dir="$2" kube_config namespace pod description
  # shellcheck source=../kube/kubeconfig-source.sh
  source "$AFON_ROOT/scripts/kube/kubeconfig-source.sh"
  kube_config=$(kubeconfig_path "$stack")
  while true; do
    if [ -s "$kube_config" ]; then
      # RESTARTS is the 5th column with -A, and reads like "3 (2m ago)"
      while read -r namespace pod; do
        [ -n "$pod" ] || continue
        # A pod that Helm has just uninstalled is not found: keep the snapshot taken while it was there, not replace it by the error.
        description=$(KUBECONFIG="$kube_config" kubectl describe pod -n "$namespace" "$pod" 2>&1) || continue
        {
          echo "--- describe of pod $namespace/$pod at $(date -u +%H:%M:%S)"
          echo "$description" | tail -40
          echo "--- logs of pod $namespace/$pod"
          KUBECONFIG="$kube_config" kubectl logs -n "$namespace" "$pod" --all-containers=true --tail=100 --prefix=true 2>&1
          echo "--- previous logs of pod $namespace/$pod"
          KUBECONFIG="$kube_config" kubectl logs -n "$namespace" "$pod" --all-containers=true --previous --tail=100 --prefix=true 2>&1
        } > "$dir/$namespace.$pod.tmp" 2>&1 || true
        mv -f "$dir/$namespace.$pod.tmp" "$dir/$namespace.$pod.txt" 2> /dev/null || true
      done < <(KUBECONFIG="$kube_config" kubectl get pods -A --no-headers 2> /dev/null | awk '$5 != 0 {print $1, $2}')
    fi
    sleep "${CRASH_WATCH_SECONDS:-30}"
  done
}

# Directory the pods that restarted while the stack was set up are snapshotted in, and the pid of the watcher that does it
CRASH_DIR=
CRASH_WATCHER=0

start_crash_watch() {
  CRASH_DIR=$(mktemp -d)
  watch_crashing_pods "$1" "$CRASH_DIR" > /dev/null 2>&1 &
  CRASH_WATCHER=$!
}

stop_crash_watch() {
  if [ "$CRASH_WATCHER" -ne 0 ]; then
    kill "$CRASH_WATCHER" 2> /dev/null || true
    wait "$CRASH_WATCHER" 2> /dev/null || true
    CRASH_WATCHER=0
  fi
}

# Prints what the watcher kept of the pods that restarted, which Helm may have uninstalled since, then removes it.
print_crash_snapshots() {
  local file
  [ -n "$CRASH_DIR" ] && [ -d "$CRASH_DIR" ] || return 0
  banner "Pods that restarted during the setup, as last seen before Helm could roll them back"
  for file in "$CRASH_DIR"/*.txt; do
    [ -e "$file" ] || continue
    cat "$file"
  done
  rm -rf "$CRASH_DIR"
  CRASH_DIR=
}

# Sets up the comma-separated stacks $1, in order, exiting if any fails.  Each stack is recorded in SETUP_STACKS
# before being set up, so that a stack whose setup failed part way is also handled by finish_stacks, which is run
# on exit, however the script exits.
setup_stacks() {
  local stack start result
  if [ -z "$1" ]; then
    return
  fi
  for stack in ${1//,/ }; do
    SETUP_STACKS+=("$stack")
    banner "Setting up stack $stack"
    start=$SECONDS
    start_crash_watch "$stack"
    # each stack logs to a file of its own, <stack-id>.log, so that stacks set up at the same time, eg by other runs,
    # have their output apart; the environment applies to this command only
    if AFON_LOGGING_FILE="$(stack_log_name "$stack")" with_progress "setting up stack $stack" run_afon manage-stack setup "$stack"; then
      stop_crash_watch
      rm -rf "$CRASH_DIR"
    else
      stop_crash_watch
      result="stack $stack failed to set up in $(elapsed_since $start): see $(AFON_LOGGING_FILE="$(stack_log_name "$stack")" afon_log_file)"
      record "$result: tests not run"
      error "Stack ${result#stack }: not running the tests"
      diagnose_failed_setup "$stack"
      exit 1
    fi
    result="stack $stack set up in $(elapsed_since $start) (log in $(AFON_LOGGING_FILE="$(stack_log_name "$stack")" afon_log_file))"
    record "$result"
    success "Stack ${result#stack }"
  done
}

# Prints the stacks of SETUP_STACKS in reverse order, the order in which to tear them down.
reversed_setup_stacks() {
  local index
  index=$((${#SETUP_STACKS[@]} - 1))
  while [ $index -ge 0 ]; do
    echo "${SETUP_STACKS[$index]}"
    index=$((index - 1))
  done
}

# Prints the commands deleting the stacks of SETUP_STACKS, in the order in which to run them.
print_delete_commands() {
  local stack
  for stack in $(reversed_setup_stacks); do
    echo "  $(afon_command_line manage-stack delete "$stack")"
  done
}

# Checks, before the stacks are set up, that the certs of the domain names of their clouds are available (always: it takes seconds, and a
# missing cert fails the setup after 35 minutes), with the afon command
# '<cloud>-issue-cert --check' of each cloud once, so that a missing cert stops the run at once, and not after the time that the setup
# waits for the cert, ie 20 minutes after the deploy, after being refused by Let's Encrypt, which allows 5 certs a week of the same names.
check_certs() {
  local stack cloud checked=" " failed=0
  for stack in ${1//,/ }; do
    cloud="${stack%%-*}"
    case "$cloud" in
      aws|azure|gcp) ;;
      *) continue ;;
    esac
    case "$checked" in *" $cloud "*) continue ;; esac
    checked="$checked$cloud "
    banner "Checking the certs of $cloud"
    if ! run_afon "$cloud-issue-cert" --check; then
      failed=1
    fi
  done
  if [ $failed -ne 0 ]; then
    record "certs missing: stacks not set up, tests not run"
    error "Certs are missing, see above: not setting up the stacks"
    exit 1
  fi
}

# Tears down the stacks of SETUP_STACKS, in reverse order, with the afon command 'manage-stack delete <stack>',
# trying all of them, and returning non-zero if any fails.
teardown_stacks() {
  local stack start result failed=0
  for stack in $(reversed_setup_stacks); do
    banner "Tearing down stack $stack"
    start=$SECONDS
    # to the log of its setup, <stack-id>.log
    if AFON_LOGGING_FILE="$(stack_log_name "$stack")" with_progress "tearing down stack $stack" run_afon manage-stack delete "$stack"; then
      result="stack $stack torn down in $(elapsed_since $start)"
      record "$result"
      success "Stack ${result#stack }"
    else
      result="stack $stack failed to tear down in $(elapsed_since $start):"
      result="$result delete it with '$(afon_command_line manage-stack delete "$stack")'"
      record "$result"
      warning "Stack ${result#stack }"
      failed=1
    fi
  done
  return $failed
}

# The EXIT trap of the script, which finishes any set up stacks, keeping the exit status, unless a teardown fails.  Never tears down the set up
# stacks if the script was interrupted, as a setup may then have been stopped part way, with its tofu state still
# locked, and a teardown would take as long as the setup: it only says how to delete them.  Else it tears them
# down if --teardown is given, or says how to delete them.
finish_stacks() {
  local status=$?
  trap - EXIT
  if [ ${#SETUP_STACKS[@]} -eq 0 ]; then
    exit $status
  fi
  if [ -n "$INTERRUPTED" ]; then
    record "Interrupted: the stacks were not torn down"
    error "Interrupted: not tearing down the set up stacks, which may be part way set up.  Delete them with:"
    print_delete_commands >&2
  elif [ -n "$TEARDOWN" ]; then
    if ! teardown_stacks; then
      status=1
    fi
  else
    record "Stacks left up, as --teardown is not given"
    echo "Leaving the set up stacks up, as --teardown is not given.  Delete them with:"
    print_delete_commands
  fi
  finish_run "$INTERRUPTED"
  exit $status
}

AFON_COMMAND=()
CLI=
RESULTS_FILE=
SETUP=
SETUP_STACKS=()
INTERRUPTED=
TEARDOWN=
ENV=
LIST=
LOGGING_CONSOLE=
LOGGING_FILE=
PROGRESS=60
SELECTED=
SUITE_FILE="$DEFAULT_SUITE_FILE"
SUITE_GIVEN=
CLOUD=aws
CLOUD_GIVEN=

while [[ $# -gt 0 ]]; do
  case "$1" in
    --cli)
      CLI=true; shift ;;
    --env|-e)
      require_value "$1" "${2:-}"; ENV="$2"; shift 2 ;;
    --setup)
      require_value "$1" "${2:-}"; SETUP="$2"; shift 2 ;;
    --teardown)
      TEARDOWN=true; shift ;;
    --suite|-s)
      require_value "$1" "${2:-}"; SUITE_FILE="$2"; SUITE_GIVEN=true; shift 2 ;;
    --tests|-t)
      require_value "$1" "${2:-}"; SELECTED="$2"; shift 2 ;;
    --logging-console|-lc)
      require_value "$1" "${2:-}"; LOGGING_CONSOLE="$2"; shift 2 ;;
    --logging-file|-lf)
      require_value "$1" "${2:-}"; LOGGING_FILE="$2"; shift 2 ;;
    --progress|-p)
      require_value "$1" "${2:-}"; PROGRESS="$2"; shift 2 ;;
    --list|-l)
      LIST=true; shift ;;
    --help|-h)
      usage; exit 0 ;;
    -*)
      error "Unknown option: $1"
      usage >&2; exit 1 ;;
    *)
      CLOUD=$(echo "$1" | tr '[:upper:]' '[:lower:]'); CLOUD_GIVEN=true; shift ;;
  esac
done

case "$PROGRESS" in ''|*[!0-9]*) error "--progress must be a number of seconds, 0 for none"; exit 1 ;; esac
if [ -z "$CLOUD_GIVEN" ] && [ -z "$LIST" ]; then
  echo "No cloud given, defaulting to $CLOUD"
fi
case "$CLOUD" in
  aws|azure|gcp) ;;
  *)
    error "Unsupported cloud: $CLOUD, which should be aws, azure or gcp, the clouds of a full stack"
    usage >&2; exit 1 ;;
esac

if [ -n "$TEARDOWN" ] && [ -z "$SETUP" ]; then
  error "Option --teardown requires --setup"
  usage >&2; exit 1
fi

# Run from a cli distribution, which has no afon.sh, the commands can only be run with afon-cli.sh.
if [ -z "$CLI" ] && from_cli_distribution; then
  CLI=true
fi

if [ -n "$CLI" ] && [ ! -x "$(cli_script)" ]; then
  error "No afon-cli.sh at $(cli_script): install the cli distribution in \$AFON_HOME/cli, or set AFON_CLI_DIR to it"
  exit 1
fi
if [ -z "$CLI" ] && [ ! -x "$AFON_ROOT/afon.sh" ]; then
  error "No afon.sh at $AFON_ROOT, if running from the cli distribution: use --cli"
  exit 1
fi

# In project mode, the config of a project's TRE names its smoke member: its suite is the tests that apply there, unless --suite gives another
if [ -z "$SUITE_GIVEN" ]; then
  PROJECT_CONFIG_DIR="${AFON_HOME:-$HOME/.afon}/config${ENV:+-$ENV}"
  [ -n "${ENV:-}" ] || PROJECT_CONFIG_DIR="${AFON_CONFIG_DIR:-$PROJECT_CONFIG_DIR}"
  # grep on the files, not on a pipe from cat: grep -q ends at the first match, which kills cat, and pipefail then fails the pipeline
  if grep -Eqh '^SMOKE_MEMBER=.+' "$PROJECT_CONFIG_DIR"/*.properties 2>/dev/null; then
    SUITE_FILE="$AFON_ROOT/scripts/smoke/tests-project.csv"
  fi
fi

load_tests "$SUITE_FILE"
if [ -n "$LIST" ]; then
  list_tests; exit 0
fi

validate_tests "$SELECTED"

use_env "$ENV"

if [ -n "$CLI" ]; then
  echo "Running the afon commands with $(cli_script)"
  # Without afon-cli.sh's banner on every command, unless SPRING_MAIN_BANNER_MODE says otherwise.
  export SPRING_MAIN_BANNER_MODE="${SPRING_MAIN_BANNER_MODE:-off}"
  # TRE_CLOUD, the cloud of the stack hosting the TRE, is that of the tests, whatever the config says: afon-cli.sh passes
  # the NAME=VALUE pairs of AFON_ENVS to its java process as system properties, as does afon.sh with --exec-envs
  export AFON_ENVS="${AFON_ENVS:+$AFON_ENVS }TRE_CLOUD=$CLOUD"
fi

if [ -n "$LOGGING_CONSOLE" ]; then
  export AFON_LOGGING_CONSOLE="$LOGGING_CONSOLE"
fi

# The log of the tests is that of the stack they run against, <stack-id>.log, so that runs at the same time, eg for different
# clouds, each have a log of their own, unless given another with --logging-file or AFON_LOGGING_FILE.
if [ -n "$LOGGING_FILE" ]; then
  export AFON_LOGGING_FILE="$LOGGING_FILE"
elif [ -z "${AFON_LOGGING_FILE:-}" ]; then
  export AFON_LOGGING_FILE="$(stack_log_name "$CLOUD-full")"
fi
case "${AFON_LOGGING_FILE:-}" in
  */*|.|..) error "Invalid logging file '$AFON_LOGGING_FILE': it is a file name in the logs dir, never a path"; exit 1 ;;
esac

cd "$AFON_ROOT"

# The file the diagnostics of the failed tests, or of a failed setup of the stack $1, go to, in the logs dir, so that the logs store keeps it with
# the other logs, which it does for every *.log there, and the console, which a public repo's job log shows to all, has none of the pods' logs.
# The stack of the tests is the full one of the cloud.
diagnostics_file() {
  echo "$(dirname "$(afon_log_file)")/${1:-$CLOUD-full}-diagnostics.log"
}

# Filters stdin, what the pods log, so that no secret is stored in the clear, the repo being public: the values of passwords, secrets, tokens
# and keys, as in the commands and the errors that Afon logs (kube/Credentials), and also bearer tokens, JWTs and JSON fields as the pods print them.
mask_secrets() {
  perl -pe '
    s/(--[a-z-]*(?:password|passwd|secret|token)=)\S+/$1<redacted>/gi;
    s{([a-z][a-z0-9+.-]*://[^/\s:@]+:)[^/\s@]+(@)}{$1<redacted>$2}gi;
    s/([?&;](?:password|passwd|pwd|secret|token)=)[^&;\s"\x27]+/$1<redacted>/gi;
    s/(\b[a-z0-9_.-]*(?:password|passwd|secret|token|access_key|api_?key|private_key)\s*[=:]\s*)(?!<redacted>)[^\s"\x27,;]+/$1<redacted>/gi;
    s/("[a-z0-9_.-]*(?:password|passwd|secret|token|access_key|api_?key|private_key|credential)[a-z0-9_.-]*"\s*:\s*)"[^"]*"/$1"<redacted>"/gi;
    s/(bearer\s+)[A-Za-z0-9._~+\/=-]+/$1<redacted>/gi;
    s/\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]*/<redacted-jwt>/g;
  '
}

# Runs $2... , one of the diagnostics, for the stack $1 (the full one of the cloud if empty), and appends what it prints, with the secrets masked,
# to its diagnostics file.  Done through a file, not a pipe, so that what the diagnostics set, eg CLUSTER_DIAGNOSED, stays set.  Never fails.
save_diagnostics() {
  local stack="$1" raw
  shift
  raw=$(mktemp)
  "$@" > "$raw" 2>&1 || true
  mask_secrets < "$raw" >> "$(diagnostics_file "$stack")" || true
  rm -f "$raw"
  warning "Diagnostics in $(diagnostics_file "$stack")"
}

# The diagnostics of a stack whose setup failed, before it is torn down: points a kubeconfig of its own at the stack's cluster, if it exists, and
# prints what diagnose_cluster does.  The cluster may not exist if the setup failed early, which the diagnostics then say.
diagnose_failed_setup() {
  local stack="$1" output
  output=$(mktemp)
  save_diagnostics "$stack" diagnose_setup_of "$stack" "$output"
  rm -f "$output"
}

diagnose_setup_of() {
  local stack="$1" output="$2" kube_config
  banner "Diagnostics of the failed setup of stack $stack"
  print_crash_snapshots
  if ! run_afon "${stack%%-*}-update-kube-config" "$stack" > "$output" 2>&1; then
    echo "No kubeconfig for stack $stack, so no cluster to read the pods of:"
    tail -5 "$output"
    return 0
  fi
  kube_config=$(sed -n 's/^kubeconfig of .*: export KUBECONFIG=//p' "$output" | tail -1)
  if [ -z "$kube_config" ] || [ ! -s "$kube_config" ]; then
    echo "No kubeconfig for stack $stack, so no cluster to read the pods of"
    return 0
  fi
  KUBECONFIG="$kube_config" diagnose_cluster
}

# Prints, for a failed test, what the cluster says about the component it tests, as its failure alone does not say why,
# and the stack is torn down after the run.  Best effort: a failing kubectl never fails the run further.
diagnose_failure() {
  case "$1" in
    git)
      banner "Diagnostics of the failed test git: the Gitea pods, events and logs"
      kubectl get pods,pvc -l app.kubernetes.io/instance=gitea -o wide 2>&1 || true
      kubectl describe pods -l app.kubernetes.io/instance=gitea 2>&1 | tail -60 || true
      # The server, and the init containers that set up its database and users, are where a 500 would be explained.
      kubectl logs -l app.kubernetes.io/instance=gitea --all-containers=true --tail=200 --prefix=true 2>&1 || true
      kubectl logs -l app.kubernetes.io/instance=gitea --all-containers=true --previous --tail=100 --prefix=true 2>&1 || true
      banner "End of the diagnostics of the failed test git"
      ;;
  esac
  diagnose_cluster
}

# Set once the logs of all the pods have been printed: one dump per run is enough, as the pods are the same for every failed test.
CLUSTER_DIAGNOSED=false

# Prints the state of every pod of the cluster, the warning events, and the tail of the logs of each pod, those that crashed included, as the
# failed test may have been caused by another component.  Best effort, like diagnose_failure.
diagnose_cluster() {
  $CLUSTER_DIAGNOSED && return 0
  CLUSTER_DIAGNOSED=true
  banner "Diagnostics of the cluster: all pods, warning events and the tail of the logs of every pod"
  kubectl get pods -A -o wide 2>&1 || true
  kubectl get events -A --field-selector type=Warning --sort-by=.lastTimestamp 2>&1 | tail -50 || true
  local namespace pod
  while read -r namespace pod; do
    [ -n "$pod" ] || continue
    banner "Logs of pod $namespace/$pod"
    case "$pod" in
      polaris-deployment-*)
        # Polaris logs at DEBUG, so the last lines hold only the last request: keep its access log (which shows the 401s of the tests that
        # check a token is rejected), warnings and errors over a longer stretch.
        kubectl logs -n "$namespace" "$pod" --all-containers=true --tail=3000 --prefix=true 2>&1 | grep -aE 'access-log| WARN | ERROR ' | tail -150 || true ;;
      spark-connector-*-driver)
        # The Spark Connect driver is where a hanging session shows, and its stack traces are long.
        kubectl logs -n "$namespace" "$pod" --all-containers=true --tail=400 --prefix=true 2>&1 || true ;;
      *)
        kubectl logs -n "$namespace" "$pod" --all-containers=true --tail="${DIAGNOSE_LOG_LINES:-50}" --prefix=true 2>&1 || true ;;
    esac
    kubectl logs -n "$namespace" "$pod" --all-containers=true --previous --tail=30 --prefix=true 2>/dev/null || true
  done < <(kubectl get pods -A --no-headers -o custom-columns=NS:.metadata.namespace,NAME:.metadata.name 2>/dev/null || true)
  banner "End of the diagnostics of the cluster"
}

start_results
# On every exit, however the script exits: finishes any set up stacks
trap finish_stacks EXIT
trap 'INTERRUPTED=true; exit 130' INT
trap 'INTERRUPTED=true; exit 143' TERM
check_certs "$SETUP"
setup_stacks "$SETUP"

update_kube_config
if runs_network_smoke; then
  check_polaris_ingress
fi

# The results of the passed and failed tests, eg "test network passed in 02:11", recorded as they are, and printed
# capitalised, as are those of the stacks, eg "stack aws-full set up in 17:01".
PASSED=()
FAILED=()
for test_line in "${TESTS[@]}"; do
  name=$(test_field "$test_line" 1)
  command=$(test_field "$test_line" 2)
  # <cloud> in the args is the cloud of the stack tested, so that the suite serves every cloud
  args=$(test_field "$test_line" 3)
  args="${args//<cloud>/$CLOUD}"
  is_selected "$name" || continue
  banner "Running test $name: $(afon_command_line "$command" $args)"
  start=$SECONDS
  # The args are left unquoted, to split them on spaces.
  if MAVEN_OPTS="${MAVEN_OPTS:-} $QUIET_MAVEN_OPTS" with_progress "running test $name" run_afon "$command" $args; then
    result="test $name passed in $(elapsed_since $start)"
    PASSED+=("$result")
    record "$result"
    success "Test ${result#test }"
  else
    result="test $name failed in $(elapsed_since $start)"
    FAILED+=("$result")
    record "$result"
    error "Test ${result#test }: see $(afon_log_file)"
    save_diagnostics "" diagnose_failure "$name"
  fi
done

echo
banner "Regression summary (log in $(afon_log_file))"
# Empty arrays are guarded, as expanding them fails under set -u in bash 3.2, the macOS default.
if [ ${#PASSED[@]} -gt 0 ]; then
  for result in "${PASSED[@]}"; do
    success "Test ${result#test }"
  done
fi
if [ ${#FAILED[@]} -gt 0 ]; then
  for result in "${FAILED[@]}"; do
    error "Test ${result#test }"
  done
fi
record "tests: ${#PASSED[@]} passed, ${#FAILED[@]} failed"
banner "Tests: ${#PASSED[@]} passed, ${#FAILED[@]} failed"
# With stacks set up, finish_stacks finishes the run on exit, after any teardown.
if [ ${#SETUP_STACKS[@]} -eq 0 ]; then
  finish_run
fi
[ ${#FAILED[@]} -eq 0 ]
