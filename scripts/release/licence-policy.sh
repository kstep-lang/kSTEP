#!/usr/bin/env bash
# Sourced by bundle-desktop-natives.sh and check-app-linkage.sh (ADR-0154): which SPDX expressions may be bundled.

# licence_denied <expression>: succeeds if the expression must not be bundled. Every AND part needs an acceptable
# choice: AGPL and SSPL never, GPL only with an exception ("WITH ...") or with an "OR" alternative that is not GPL.
licence_denied() {
  printf '%s\n' "$1" | awk '
    {
      gsub(/[()]/, " ")
      if ($0 ~ /(^| )(AGPL|SSPL)-/) exit 0
      n = split($0, parts, / AND /)
      for (i = 1; i <= n; i++) {
        m = split(parts[i], alts, / OR /); ok = 0
        for (j = 1; j <= m; j++) {
          a = alts[j]; gsub(/^ +| +$/, "", a)
          if (a != "" && (a !~ /^GPL-/ || a ~ / WITH /)) ok = 1
        }
        if (!ok) exit 0
      }
      exit 1
    }'
}
