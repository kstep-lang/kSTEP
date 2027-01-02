#!/usr/bin/env bash
# Pure helpers of verify-desktop-deb.sh (sourced; also unit-tested in test-release-scripts.sh, ADR-0243).

# desktop_deb_clean_precondition <depends-file> : exit 0 when the machine has none of the packages that would hide a
# missing Depends entry (everything in the file except libc6, libstdc++6 and libgcc-s1, plus the X test tools).
# Prints the offending package otherwise. Needs dpkg-query; without it the precondition fails.
desktop_deb_clean_precondition() {
  local pkg status
  command -v dpkg-query >/dev/null 2>&1 || { echo "dpkg-query not available: cannot check that the machine is clean"; return 1; }
  while IFS= read -r pkg; do
    case "$pkg" in "" | libc6 | libstdc++6 | libgcc-s1) continue ;; esac
    status="$(dpkg-query -W -f='${db:Status-Status}' "$pkg" 2>/dev/null)" || status=""
    if [ "$status" = "installed" ]; then
      echo "$pkg is already installed: this is not a clean machine, a missing Depends entry would go unnoticed"
      return 1
    fi
  done <<EOL
$(sed -e 's/#.*//' -e 's/([^)]*)//g' -e 's/[[:space:]]//g' "$1" | tr '|' '\n')
xvfb
xauth
x11-utils
EOL
}
