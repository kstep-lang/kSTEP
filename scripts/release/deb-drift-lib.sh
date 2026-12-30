#!/usr/bin/env bash
# Pure helpers for the Depends drift check of verify-deb.sh (sourced; also unit-tested in test-release-scripts.sh).

# ldd_resolve <lib> : reads `ldd` output on stdin, prints the resolved path of <lib>.
# Handles "lib => /path (0x..)" and the dynamic loader line "/lib64/ld-linux-x86-64.so.2 (0x..)" (no "=>").
ldd_resolve() {
  awk -v l="$1" '
    $1 == l && $2 == "=>" && $3 ~ /^\// { print $3; exit }
    $2 ~ /^\(0x/ && $1 ~ /^\// { n = split($1, a, "/"); if (a[n] == l) { print $1; exit } }'
}

# depends_has_pkg <depends-field> <package> : exit 0 when <package> is literally one of the names in the
# Depends field (split on "," and "|", version constraints stripped). No regular expressions: names such as
# libstdc++6 contain metacharacters.
depends_has_pkg() {
  local names
  names="$(printf '%s\n' "$1" | tr ',|' '\n\n' | sed 's/([^)]*)//g; s/:[a-z0-9]*$//; s/^[[:space:]]*//; s/[[:space:]]*$//')"
  # Here-string, not a pipe: with pipefail an early exit of grep -q must not turn a match into a failure.
  grep -Fxq -- "$2" <<<"$names"
}

# dpkg_owner_pkg : reads `dpkg -S <path>` output on stdin, prints the owning package name (arch qualifier
# stripped). dpkg prints "diversion by <pkg> from: <path>" / "diversion by <pkg> to: <path>" /
# "local diversion ..." lines first for diverted files (e.g. /lib64/ld-linux-x86-64.so.2 on usr-merged
# Ubuntu); these are not "<pkg>: <path>" lines and are skipped.
dpkg_owner_pkg() {
  grep -v -e '^diversion by ' -e '^local diversion ' | grep -m1 -E '^[^ :]+(:[a-z0-9]+)?: /' | sed 's/:.*//'
}
