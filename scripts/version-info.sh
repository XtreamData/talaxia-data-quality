#!/bin/sh
# Writes what a Docker image is built from, as JSON: the product version (VERSION), the Git commit, the release tag
# when the commit has one, and the build time. Used by the Dockerfiles; the repository's .git may be absent (then the
# commit is "unknown").
#
#   version-info.sh <folder with VERSION, HEAD, packed-refs and refs/> <output file>
set -eu
src=$1
out=$2
version=$(tr -d ' \r\n' < "$src/VERSION")
commit=unknown
head=$(cat "$src/HEAD" 2>/dev/null || true)
case "$head" in
  "ref: "*)
    ref=${head#ref: }
    commit=$(cat "$src/$ref" 2>/dev/null || awk -v r="$ref" '$2 == r { print $1 }' "$src/packed-refs" 2>/dev/null || true)
    ;;
  ?*) commit=$head ;;
esac
[ -n "$commit" ] || commit=unknown
tag=""
if [ "$commit" != unknown ]; then
  for f in "$src"/refs/tags/*; do
    [ -f "$f" ] && [ "$(cat "$f")" = "$commit" ] && tag=$(basename "$f")
  done
  # packed tags: "<sha> refs/tags/<name>", and for annotated tags a following "^<sha of the commit>"
  [ -n "$tag" ] || tag=$(awk -v c="$commit" '
      /^\^/ { if (substr($1, 2) == c && last != "") print last; next }
      { last = ""; if ($2 ~ /^refs\/tags\//) { last = substr($2, 11); if ($1 == c) print last } }' "$src/packed-refs" 2>/dev/null | head -1)
fi
short=$(printf '%s' "$commit" | cut -c1-7)
built=$(date -u +%Y-%m-%dT%H:%MZ)
printf '{"version":"%s","commit":"%s","tag":"%s","built":"%s"}\n' "$version" "$short" "$tag" "$built" > "$out"
cat "$out"
