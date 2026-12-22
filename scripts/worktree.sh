#!/bin/sh
# Sets up a fresh worktree: writes application-dev.conf from application-dev.conf.example, with the worktree's dev
# settings. Overwrites an existing application-dev.conf. Run it from inside the worktree; any copy of the script works.
#
#   sh scripts/worktree.sh
set -eu

if [ "$(git rev-parse --path-format=absolute --git-dir)" = "$(git rev-parse --path-format=absolute --git-common-dir)" ]; then
  echo "worktree.sh: $(pwd) is the main checkout, not a worktree; run it from inside the worktree" >&2
  exit 1
fi

cd "$(git rev-parse --show-toplevel)"
conf=application-dev.conf
cp application-dev.conf.example "$conf"

# Replaces the key's line, commented out or not, or appends one when the example has none.
set_key() {
  if grep -Eq "^#? *$1=" "$conf"; then
    sed -E "s|^#? *$1=.*|$1=$2|" "$conf" > "$conf.tmp"
    mv "$conf.tmp" "$conf"
  else
    echo "$1=$2" >> "$conf"
  fi
}

set_key db.engine sqlite
set_key dev.user developer
set_key dev.password password
set_key dev.restart_pipeline false
set_key server.port 0
