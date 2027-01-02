#!/usr/bin/env bash
# Sourced by the scripts that compare properties files.

# diff_properties <file> <other-file> [name] [other-name]: prints the names of the properties that differ between two versions of a
# properties file, by default the local and the vault one, with
# their values only if SHOW_VALUES.  A quoted value may span lines, eg a private key.  The last definition of a property
# is the one used.
diff_properties(){
  awk -v quote="'" -v show="${SHOW_VALUES:-false}" -v one="${3:-local}" -v two="${4:-vault}" '
    # A property is printed as one line, so that they can be sorted: \001 stands for the line breaks of its values.
    function shown(side, n,    text) {
      if (show != "true" || !((side, n) in value)) return ""
      text = value[side, n]
      gsub(/\n/, "\001           ", text)
      return "\001    " (side == "local" ? one : two) ": " text
    }
    {
      side = (FILENAME == ARGV[1]) ? "local" : "vault"
      if (side != previous) { open = ""; previous = side }
      if (open != "") {
        value[side, name] = value[side, name] "\n" $0
        if (index($0, open)) open = ""
        next
      }
      line = $0
      sub(/^[ \t]*(export[ \t]+)?/, "", line)
      if (line !~ /^[A-Za-z_][A-Za-z0-9_.-]*=/) next
      name = substr(line, 1, index(line, "=") - 1)
      value[side, name] = substr(line, index(line, "=") + 1)
      names[name] = 1
      first = substr(value[side, name], 1, 1)
      if ((first == "\"" || first == quote) && !index(substr(value[side, name], 2), first)) open = first
    }
    END {
      for (n in names) {
        if (!(("local", n) in value)) state = "only in " two
        else if (!(("vault", n) in value)) state = "only in " one
        else if (value["local", n] != value["vault", n]) state = "differs"
        else continue
        print "  " n ": " state shown("local", n) shown("vault", n)
      }
    }' "$1" "$2" | sort | tr '\001' '\n'
}
