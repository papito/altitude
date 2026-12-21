#!/bin/sh
# Sets up a fresh worktree: writes application-dev.conf from application-dev.conf.example, with the worktree's dev
# settings. Overwrites an existing application-dev.conf.
#
#   sh scripts/worktree.sh
set -eu

cd "$(dirname "$0")/.."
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
set_key dev.restart_pipeline true
set_key server.port 0
