#!/usr/bin/env bash
# Starts, stops and tells the status of the afon-portal executable jar, run in the background
# Looks for the jar in the dir specified by the env $AFON_PORTAL_DIR,
# falling back on the script dir.
set -euo pipefail

usage(){
  echo "Usage: $0 [start|stop|status] [--home <dir>] [--port <port>] [--theme <theme>] [--no-open] [--<property>=<value>...]"
  echo "Runs the Afon portal in the background, one per afon home dir.  The action defaults to start."
  echo "  start:                                    starts the portal and opens its sign in link in the default browser."
  echo "  stop:                                     stops it."
  echo "  status:                                   says whether it is running, with its sign in link, and exits with 0 if it is, else 3."
  echo "options, those with an AFON_* env var settable either way (a flag wins over its env var):"
  echo "  --home / AFON_HOME:                       the afon home dir.  Defaults to '$HOME/.afon'."
  echo "  --port:                                   the port to listen on, on 127.0.0.1 only.  Defaults to 8470."
  echo "  --theme:                                  the theme.  Defaults to AFON_THEME of the config, else emrys-afon."
  echo "  --no-open:                                only print the sign in link, without opening it."
  echo "  --<property>=<value>:                     passed to the portal as it is, eg --afon.portal.token=<token>."
  echo "  AFON_LOGGING (env only):                  the file logging level.  Defaults to 'INFO'.  The file logs are found in 'AFON_HOME/logs'."
  echo "  AFON_LOGGING_CONSOLE (env only):          the console logging level.  Defaults to 'WARN'."
  echo "  AFON_LOGGING_FILE (env only):             the name of the log file in 'AFON_HOME/logs'.  Defaults to 'afon-portal.log'."
  echo "  AFON_CLI_DIR (env only):                  the dir of the afon-cli.sh that the commands shown name.  Defaults to 'AFON_HOME/cli'."
  echo "  AFON_PORTAL_DIR (env only):               the portal distribution dir this script lives in.  Auto-detected."
}

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
AFON_PORTAL_DIR="${AFON_PORTAL_DIR:-"$SCRIPT_DIR"}"
if [ "$AFON_PORTAL_DIR" == "$SCRIPT_DIR" ] && [[ "$SCRIPT_DIR" == *"afon-portal/src/main/script"* ]]; then
  echo "AFON_PORTAL_DIR not set.  Looking for afon-portal jar in mvn target dir."
  AFON_PORTAL_DIR="$SCRIPT_DIR/../../../target"
fi

AFON_HOME="${AFON_HOME:-$HOME/.afon}"
OPEN=true
ARGS=()
ACTION=
while [[ $# -gt 0 ]]; do
  case "$1" in
    start|stop|status)
      [ -z "$ACTION" ] || { echo "More than one action: $ACTION $1" >&2; exit 1; }
      ACTION="$1"; shift ;;
    --home|--port|--theme)
      [[ $# -gt 1 ]] || { echo "No value for $1" >&2; exit 1; }
      case "$1" in
        --home) AFON_HOME="$2" ;;
        --port) ARGS+=("--server.port=$2") ;;
        --theme) ARGS+=("--afon.portal.theme=$2") ;;
      esac
      shift 2 ;;
    --no-open)
      OPEN=false; shift ;;
    --help|-h)
      usage; exit 0 ;;
    --*=*)
      ARGS+=("$1"); shift ;;
    *)
      echo "Unknown action or option: $1" >&2; usage >&2; exit 1 ;;
  esac
done

PID_FILE="$AFON_HOME/portal/afon-portal.pid"
# what the portal writes to the console, which has the sign in link, so only the user may read it
OUT_FILE="$AFON_HOME/logs/afon-portal.out"
START_TIMEOUT=60
STOP_TIMEOUT=30

# Sets PID to that of the portal of this home dir, if running.  The pid of one that died may have been given to another process since.
running(){
  PID="$(cat "$PID_FILE" 2>/dev/null || true)"
  [ -n "$PID" ] && [[ "$(ps -ww -p "$PID" -o command= 2>/dev/null)" == *" -jar "*afon-portal*.jar* ]]
}

link(){
  sed -n 's/^Afon portal: //p' "$OUT_FILE" 2>/dev/null | tail -1
}

status(){
  if running; then
    echo "Afon portal is running, pid $PID: $(link)"
  else
    echo "Afon portal is not running."
    return 3
  fi
}

stop(){
  if ! running; then
    rm -f "$PID_FILE"
    echo "Afon portal is not running."
    return 0
  fi
  kill "$PID"
  for ((i = 0; i < STOP_TIMEOUT * 5; i++)); do
    if ! running; then
      rm -f "$PID_FILE"
      echo "Afon portal stopped."
      return 0
    fi
    sleep 0.2
  done
  echo "Afon portal, pid $PID, has not stopped after ${STOP_TIMEOUT}s." >&2
  return 1
}

# The jar is compiled for this major version of Java: an older one fails on it with an UnsupportedClassVersionError, and a newer one is
# not supported by Spark.  Only needed to start the portal, not to stop it or tell its status.
JAVA_REQUIRED=21

check_java(){
  local path version=
  path="$(command -v java || true)"
  if [ -n "$path" ]; then
    # Only the line with the version, as java precedes it with others, eg when JAVA_TOOL_OPTIONS is set.
    version="$(java -version 2>&1 | sed -nE 's/.* version "([^"]+)".*/\1/p' | head -1 || true)"
  fi
  [ "${version%%[.+-]*}" != "$JAVA_REQUIRED" ] || return 0
  if [ -z "$path" ]; then
    echo "Java $JAVA_REQUIRED is required, but there is no java on the PATH." >&2
  else
    echo "Java $JAVA_REQUIRED is required, but the java on the PATH, $path, is version ${version:-unknown}." >&2
  fi
  echo "Put the bin dir of a JDK $JAVA_REQUIRED first on the PATH.  If none is installed, 'afon-cli-scripts.sh local-setup' installs one." >&2
  return 1
}

start(){
  if running; then
    echo "Afon portal is already running, pid $PID: $(link)"
    return 0
  fi
  check_java || return 1

  local jar
  jar="$(ls "$AFON_PORTAL_DIR"/afon-portal*.jar 2>/dev/null | grep -v '\.original$' | head -1 || true)"
  if [ -z "$jar" ]; then
    echo "The afon-portal jar not found in the $AFON_PORTAL_DIR." >&2
    return 1
  fi

  mkdir -p "$AFON_HOME/logs" "$AFON_HOME/portal"
  # why it fails to start is in the log, which earlier runs have written to too
  local log="$AFON_HOME/logs/${AFON_LOGGING_FILE:-afon-portal.log}" logged=0
  [ -f "$log" ] && logged=$(($(wc -l < "$log")))
  rm -f "$OUT_FILE"
  # macOS ships bash 3.2, which throws "unbound variable" expanding "${ARGS[@]}" under set -u
  # when ARGS is empty (fixed in bash 4.4+), so guard the expansion instead of using it directly.
  (umask 077 && : > "$OUT_FILE")
  nohup java \
      -Dafon.home="$AFON_HOME" \
      -Dafon.logging="${AFON_LOGGING:-INFO}" \
      -Dafon.logging.console="${AFON_LOGGING_CONSOLE:-WARN}" \
      -Dafon.logging.file="${AFON_LOGGING_FILE:-afon-portal.log}" \
      -Dslf4j.provider=ch.qos.logback.classic.spi.LogbackServiceProvider \
      -Dslf4j.internal.verbosity=WARN \
      -jar "$jar" --afon.portal.open="$OPEN" ${ARGS[@]+"${ARGS[@]}"} > "$OUT_FILE" 2>&1 < /dev/null &
  local pid=$!
  echo "$pid" > "$PID_FILE"

  # the link is printed once the portal is listening
  for ((i = 0; i < START_TIMEOUT * 5; i++)); do
    if [ -n "$(link)" ]; then
      echo "Afon portal started, pid $pid: $(link)"
      return 0
    fi
    if ! kill -0 "$pid" 2>/dev/null; then
      rm -f "$PID_FILE"
      echo "Afon portal failed to start.  See $log and $OUT_FILE" >&2
      # the reason that Spring Boot gives, else the end of what was written to the console
      local why
      why="$(tail -n +$((logged + 1)) "$log" 2>/dev/null | sed -n '/^Description:/,/^Action:/p' | sed '1d;$d;/^$/d')"
      if [ -n "$why" ]; then echo "$why" >&2; else tail -20 "$OUT_FILE" >&2; fi
      return 1
    fi
    sleep 0.2
  done
  echo "Afon portal, pid $pid, has not started after ${START_TIMEOUT}s.  See $OUT_FILE" >&2
  return 1
}

"${ACTION:-start}"
