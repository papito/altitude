#!/bin/sh
set -eu

if [ "$(git rev-parse --path-format=absolute --git-dir)" = "$(git rev-parse --path-format=absolute --git-common-dir)" ]; then
  echo "worktree.sh: $(pwd) is the main checkout, not a worktree; run it from inside the worktree" >&2
  exit 1
fi

cd "$(git rev-parse --show-toplevel)"
conf=application-dev.conf
cp application-dev.conf.example "$conf"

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
set_key server.port $((20000 + $(pwd | cksum | cut -d' ' -f1) % 10000))
