config-validate

Validates the config files, for a stack if given.

Usage:
  afon-cli.sh config-validate
  afon-cli.sh config-validate -s <stack-id>
  afon-cli.sh config-validate -c <cloud>

Reports, by file:
  ERROR       missing files, catalogs sharing a bucket and, given a stack, what it needs that is not set
  WARNING     unknown properties, naming and, without a stack, what any stack needs that is not set
  OPTIONAL    optional properties that are not set

Exits with 1 if there are errors.
