#!/bin/sh
set -eu

repo=https://github.com/renegade-otter/altitude-doc-images.git
src=images
cache="${XDG_CACHE_HOME:-$HOME/.cache}/altitude/doc-images"
dest="$cache/$src"

if [ -d "$dest" ]; then
  echo "$dest"
  exit 0
fi

command -v git >/dev/null 2>&1 || { echo "sample-images: git is needed to fetch the images" >&2; exit 1; }

mkdir -p "$cache"
# On the destination's file system: from another one, mv would copy, and a stop midway would leave a folder that looks whole
tmp=$(mktemp -d "$cache/.download.XXXXXX")
trap 'rm -rf "$tmp"' EXIT INT TERM

echo "Fetching $src from $repo (once)" >&2
git clone --quiet --depth 1 --filter=blob:none --sparse "$repo" "$tmp/repo" >&2 ||
  { echo "sample-images: could not clone $repo" >&2; exit 1; }
git -C "$tmp/repo" sparse-checkout set "$src" >&2 ||
  { echo "sample-images: could not fetch the $src folder" >&2; exit 1; }
[ -d "$tmp/repo/$src" ] || { echo "sample-images: $repo has no $src folder" >&2; exit 1; }

mv "$tmp/repo/$src" "$dest"
echo "$dest"
