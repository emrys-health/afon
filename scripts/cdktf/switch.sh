#!/usr/bin/env bash
if [ -z "$CDKTF_ENV" ]; then
  echo "Action cdktf-switch requires option --cdktf-env"
  usage; exit 0
fi
CDKTF_ENV_DIR="$CDKTF_DIR-$CDKTF_ENV"
# Nothing is said, nor switched, if the cdktf dir is already that of the env, as when the commands run by a command do not switch again.
if [ -L "$CDKTF_DIR" ] && [ "$(readlink "$CDKTF_DIR")" == "$CDKTF_ENV_DIR" ]; then
  # The env dir may be missing: CDKTF cannot create it through the symlink.
  mkdir -p "$CDKTF_ENV_DIR"
else
  if [ -L "$CDKTF_DIR" ]; then
    rm $CDKTF_DIR
  elif [ -d "$CDKTF_DIR" ]; then
    echo "$CDKTF_DIR is not a symlink. Moving $CDKTF_DIR to $CDKTF_ENV_DIR"
    echo "NOTE:  You may have used option --env instead of narrower --cdktf-env."
    mv $CDKTF_DIR $CDKTF_ENV_DIR
  fi
  # After the move above, which would otherwise move the cdktf dir inside the env dir.
  mkdir -p "$CDKTF_ENV_DIR" "$(dirname "$CDKTF_DIR")"
  ln -s $CDKTF_ENV_DIR $CDKTF_DIR
  echo "Switched to cdktf env $CDKTF_ENV"
fi
