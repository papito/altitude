#!/bin/sh
# Downloads the sample Library images, the images folder of the public altitude-doc-images repository with all its
# subfolders, into the per-user cache, and prints its path. Run as `make sample-images`.
#
#   sh scripts/sample-images.sh
#
# A browser check imports that folder to fill a Library. The download happens once: a later run finds the folder and
# prints it without touching the network. The folder appears only once the download is whole, so a run stopped half
# way leaves nothing behind and the next one starts over. To fetch the images again, delete the folder.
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
# Beside the destination, so the last step is a rename within one file system
tmp=$(mktemp -d "$cache/.download.XXXXXX")
trap 'rm -rf "$tmp"' EXIT INT TERM

echo "Fetching $src from $repo (once)" >&2
# A shallow clone of the tree alone; the checkout fetches only the files of the one folder and its subfolders
git clone --quiet --depth 1 --filter=blob:none --sparse "$repo" "$tmp/repo" >&2 ||
  { echo "sample-images: could not clone $repo" >&2; exit 1; }
git -C "$tmp/repo" sparse-checkout set "$src" >&2 ||
  { echo "sample-images: could not fetch the $src folder" >&2; exit 1; }
[ -d "$tmp/repo/$src" ] || { echo "sample-images: $repo has no $src folder" >&2; exit 1; }

mv "$tmp/repo/$src" "$dest"
echo "$dest"
