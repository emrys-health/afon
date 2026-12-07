manage-stack export-hcl

Exports the plan of a stack in HCL, to read it or to take it elsewhere.  Synthesises the stack from the config, without
deploying it, into <dir>/cdk.tf with its assets.  <dir> defaults to $AFON_CDKTF/stacks/<stack-id>/hcl.  The plan in JSON
and the state are left as they are.

The HCL has the backend of the stack, ie its tofu state in the cdktf dir, so running tofu apply or tofu destroy on it
acts on the deployed stack.  It holds the same secrets as the plan in JSON, so protect it likewise.

<dir> must not have a plan in JSON, eg that of the stack, which the HCL would declare again.

Usage:
  afon-cli.sh manage-stack export-hcl <stack-id> [<dir>]
