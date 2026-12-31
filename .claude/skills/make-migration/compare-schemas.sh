#!/usr/bin/env bash
set -euo pipefail

[ $# -ge 2 ] || { echo "Usage: [BASE=<ref>] [ROWS=<file.sql>] $0 <version> <key>..." >&2; exit 2; }
version=$1
shift
rows=$(cat "${ROWS:-/dev/null}")

cd "$(dirname "$0")/../../.."
migrations=altitude/resources/migrations
base=$(git merge-base HEAD "${BASE:-origin/trunk}")
image=$(grep -hoE 'pgvector/pgvector:[^ ]+' compose.test.yaml)
container=make-migration-$$
work=$(mktemp -d)
trap 'docker rm -fv "$container" >/dev/null 2>&1 || true; rm -rf "$work"' EXIT

# ADD COLUMN puts a column last, so equal schemas can dump their columns in different orders. SQLite quotes the name of a
# renamed table, and then dumps it with IF NOT EXISTS
normalize() {
  perl -ne 'next if /^\\/; unless (/^INSERT/) { s/--.*//; s/^(CREATE TABLE) IF NOT EXISTS "(\w+)"/$1 $2/; tr/(),;"/\n/ } print' |
    sed -E 's/[[:space:]]+/ /g; s/^ //; s/ $//' | { grep -v '^$' || true; } | LC_ALL=C sort
}

for engine in sqlite postgres; do
  git show "$base:$migrations/$engine/all.sql" >"$work/$engine-upgraded.sql"
  printf '%s\n' "$rows" >>"$work/$engine-upgraded.sql"
  for key in "$@"; do
    cat "$migrations/$engine/$version/$key.sql" >>"$work/$engine-upgraded.sql"
    echo >>"$work/$engine-upgraded.sql"
  done
  cp "$migrations/$engine/all.sql" "$work/$engine-fresh.sql"
done

docker run -d --name "$container" -e POSTGRES_PASSWORD=scratch "$image" >/dev/null
# Over TCP: the image's setup runs a temporary server that answers on the socket alone
until docker exec "$container" pg_isready -h 127.0.0.1 -U postgres -q; do sleep 1; done

for kind in upgraded fresh; do
  sqlite3 -bail "$work/$kind.db" <"$work/sqlite-$kind.sql"
  sqlite3 "$work/$kind.db" .dump | normalize >"$work/sqlite-$kind.txt"

  docker exec "$container" createdb -U postgres "$kind"
  docker exec -i "$container" psql -U postgres -q -v ON_ERROR_STOP=1 --single-transaction "$kind" \
    <"$work/postgres-$kind.sql" >/dev/null
  docker exec "$container" pg_dump -U postgres --column-inserts "$kind" | normalize >"$work/postgres-$kind.txt"
done

status=0
for engine in sqlite postgres; do
  echo "== $engine: < upgraded, > fresh"
  if diff "$work/$engine-upgraded.txt" "$work/$engine-fresh.txt"; then echo "No difference"; else status=1; fi
done
exit $status
