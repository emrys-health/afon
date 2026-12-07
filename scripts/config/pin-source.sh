#!/usr/bin/env bash
# Sourced by afon-cli.sh and afon-cli-scripts.sh, to pin the env of a command: the config and cdktf dirs are symlinks that an env switch
# re-points for every session, so they are resolved once, when the command starts, and the commands that it runs inherit them:
#   AFON_CONFIG_DIR, the dir that AFON_CONFIG_LINK pointed to; AFON_CDKTF and AFON_CDKTF_PINNED, the dir that AFON_CDKTF_LINK pointed to.

# Prints the dir that the given symlink points to, or the given path if it is not a symlink to a dir.
resolve_dir_link(){
  if [ -L "$1" ] && [ -d "$1" ]; then
    (cd -P "$1" > /dev/null && pwd -P)
  else
    echo "$1"
  fi
}

# Before any env switch: an inherited pinned cdktf dir goes back to being the symlink, which is what a switch acts on.
unpin_cdktf(){
  if [ -n "${AFON_CDKTF_PINNED:-}" ] && [ "${AFON_CDKTF:-}" == "$AFON_CDKTF_PINNED" ]; then
    AFON_CDKTF="$AFON_CDKTF_LINK"
  fi
}

# After any env switch.  The args are non-empty if the config, respectively the cdktf, env was just switched: an inherited pin is
# otherwise kept, unless it is that of another home or cdktf dir.
pin_dirs(){
  if [ -n "$1" ] || [ -z "${AFON_CONFIG_DIR:-}" ] || [ "${AFON_CONFIG_LINK:-}" != "$AFON_HOME/config" ]; then
    AFON_CONFIG_LINK="$AFON_HOME/config"
    AFON_CONFIG_DIR="$(resolve_dir_link "$AFON_CONFIG_LINK")"
  fi
  if [ -n "$2" ] || [ -z "${AFON_CDKTF_PINNED:-}" ] || [ "${AFON_CDKTF_LINK:-}" != "$AFON_CDKTF" ]; then
    AFON_CDKTF_LINK="$AFON_CDKTF"
    AFON_CDKTF_PINNED="$(resolve_dir_link "$AFON_CDKTF_LINK")"
  fi
  AFON_CDKTF="$AFON_CDKTF_PINNED"
  export AFON_CONFIG_LINK AFON_CONFIG_DIR AFON_CDKTF AFON_CDKTF_LINK AFON_CDKTF_PINNED
}
