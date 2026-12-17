#!/bin/sh
# Downloads the sample Library images, photos of vintage cars from the public altitude-doc-images repository, into the
# per-user cache, and prints their folder. Run as `make sample-images`.
#
#   sh scripts/sample-images.sh
#
# A browser check imports that folder to fill a Library. The download happens once: a later run finds the folder and
# prints it without touching the network. The folder appears only once the download is whole, so a run stopped half
# way leaves nothing behind and the next one starts over. To fetch the images again, delete the folder.
set -eu

repo=https://github.com/renegade-otter/altitude-doc-images.git
set_name=vintage-cars
cache="${XDG_CACHE_HOME:-$HOME/.cache}/altitude/doc-images"
dest="$cache/$set_name"

if [ -d "$dest" ]; then
  echo "$dest"
  exit 0
fi

command -v git >/dev/null 2>&1 || { echo "sample-images: git is needed to fetch the images" >&2; exit 1; }

mkdir -p "$cache"
# Beside the destination, so the last step is a rename within one file system
tmp=$(mktemp -d "$cache/.download.XXXXXX")
trap 'rm -rf "$tmp"' EXIT INT TERM

echo "Fetching $set_name from $repo (about 150 MB, once)" >&2
# A shallow clone of the tree alone; the checkout fetches only the files of the one folder
git clone --quiet --depth 1 --filter=blob:none --sparse "$repo" "$tmp/repo" >&2 ||
  { echo "sample-images: could not clone $repo" >&2; exit 1; }
git -C "$tmp/repo" sparse-checkout set "$set_name" >&2 ||
  { echo "sample-images: could not fetch the $set_name folder" >&2; exit 1; }
[ -d "$tmp/repo/$set_name" ] || { echo "sample-images: $repo has no $set_name folder" >&2; exit 1; }

mv "$tmp/repo/$set_name" "$dest"
echo "$dest"
