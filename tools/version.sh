#!/usr/bin/env bash
# Prints Prism's version after checking that every file holding it agrees and that CHANGELOG.md
# has notes for it. With --notes, prints those notes instead (the GitHub Release text).
set -euo pipefail
cd "$(dirname "$0")/.."
v=$(sed -n 's/^version = "\(.*\)"/\1/p' Cargo.toml | head -1)
g=$(sed -n "s/^ *version = '\(.*\)'/\1/p" java/build.gradle | head -1)
j=$(sed -n 's/.*String VERSION = "\(.*\)";/\1/p' java/core/src/main/java/prism/core/Prism.java)
if [[ -z "$v" || "$v" != "$g" || "$v" != "$j" ]]; then
  echo "versions differ: Cargo.toml '$v', java/build.gradle '$g', Prism.java '$j'" >&2; exit 1
fi
notes=$(awk -v h="## $v" '$0 == h { on = 1; next } /^## / { on = 0 } on && NF { print }' CHANGELOG.md)
if [[ -z "$notes" ]]; then echo "CHANGELOG.md has no notes for $v" >&2; exit 1; fi
if [[ "${1:-}" == --notes ]]; then printf '%s\n' "$notes"; else echo "$v"; fi
