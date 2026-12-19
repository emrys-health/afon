manage-stack status

Says whether a stack is deployed, as the tofu state that this machine has of it in the cdktf dir records.  Nothing is run, and the cloud is not asked.

Usage:
  afon-cli.sh manage-stack status <stack-id>

<stack-id> is <cloud>-<name> or <cloud>-<role>, or <cloud>-all, which says it of each stack of the cloud.

The status is one of:
  up           the state records resources
  down         there is no state, or it records no resource
  incomplete   a resource is tainted, eg as its creation did not finish
  in progress  the state is locked: a deploy or a delete is running, or one was killed and left the lock
  unknown      the state cannot be read
