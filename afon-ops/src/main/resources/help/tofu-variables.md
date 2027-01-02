tofu-variables

Gives the values of the secrets that the synthesised plan of a stack names as variables, as lines `AFON_TF_VAR <name> <value in base64>`.
The `tofu-*` commands run it for themselves.  The values are secrets, so run by hand it shows instead, with no value, which properties of the synthesised plan each
variable stands for, eg `afon_secret_05a109f277f4ca19  KC_BOOTSTRAP_ADMIN_PASSWORD`.

Usage:
  afon-cli.sh tofu-variables <stack-id>
