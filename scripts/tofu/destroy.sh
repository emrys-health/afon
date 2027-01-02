#!/usr/bin/env bash
source $AFON_ROOT/scripts/tofu/tofu-dir.sh
tofu_use_variables || exit 1
TOFU_CMD="tofu -chdir=$TOFU_DIR destroy $* -auto-approve"
echo "Executing: $TOFU_CMD"
eval "$TOFU_CMD"
