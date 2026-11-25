#!/usr/bin/env bash
# Installs or updates Talaxia Data Quality on this server and restarts it.
#
#   scripts/update.sh            the latest version (the main branch)
#   scripts/update.sh 0.1.0      a released version (its Git tag v0.1.0), for example to go back to it
#
# Data Quality fetches its JDBC drivers from the studio (Talaxia Web Studio 0.44.0 or later), so the studio must be
# installed and running. Its folder is found at ~/talaxia-web-studio, or set TALAXIA_STUDIO_DIR in .env (next to this
# repository's docker-compose.yml). The first time, this script makes the token both use (TALAXIA_DQ_TOKEN), writes it
# into both .env files and restarts the studio's server so it takes it.
set -euo pipefail
cd "$(dirname "$0")/.."

# Refuse to run anywhere but a checkout of Data Quality: run in another repository (the studio, say), "docker compose up"
# would start that repository's stack a second time under this folder's name.
is_dq() { # folder
  grep -qs '^name: talaxia-dq$' "$1/docker-compose.yml" && grep -qs '^  dq-server:' "$1/docker-compose.yml"
}
origin=$(git remote get-url origin 2>/dev/null || true)
if ! is_dq . || [ -z "$origin" ] || ! printf '%s' "$origin" | grep -qiE 'talaxia-data-quality(\.git)?/?$'; then
  echo "$(pwd) is not a checkout of Talaxia Data Quality (its Git origin: ${origin:-none})." >&2
  echo "Nothing was changed. Clone it into its own folder and run the script from there:" >&2
  echo "  git clone https://github.com/XtreamData/talaxia-data-quality ~/talaxia-data-quality" >&2
  echo "  ~/talaxia-data-quality/scripts/update.sh" >&2
  exit 1
fi

studio=""
if grep -qs '^TALAXIA_STUDIO_DIR=' .env; then
  studio=$(grep '^TALAXIA_STUDIO_DIR=' .env | tail -1 | cut -d= -f2-)
fi
studio=${studio:-$HOME/talaxia-web-studio}
if [ ! -f "$studio/docker-compose.yml" ]; then
  echo "The studio is not at $studio. Put its folder in .env, for example:" >&2
  echo "  echo TALAXIA_STUDIO_DIR=/home/me/talaxia-web-studio >> .env" >&2
  exit 1
fi
if [ "$(cd "$studio" && pwd -P)" = "$(pwd -P)" ] || is_dq "$studio" || ! grep -qsE '^[[:space:]]{2,4}server:[[:space:]]*$' "$studio/docker-compose.yml"; then
  echo "$studio does not hold the studio (Talaxia Web Studio): its docker-compose.yml has no \"server\" service," >&2
  echo "or it is Data Quality itself. Nothing was changed. Set the studio's folder in .env (TALAXIA_STUDIO_DIR)." >&2
  exit 1
fi

git fetch --quiet --tags origin
if [ $# -gt 0 ]; then
  tag="v${1#v}"
  if ! git rev-parse --quiet --verify "refs/tags/$tag" > /dev/null; then
    echo "There is no Data Quality version $tag. Released versions:" >&2
    git tag --list 'v*' --sort=-v:refname | head -10 >&2
    exit 1
  fi
  git checkout --quiet "$tag"
else
  git checkout --quiet main
  git pull --quiet --ff-only origin main
fi

touch .env
chmod 600 .env
setenv() { # file key value
  grep -v "^$2=" "$1" > "$1.tmp" 2>/dev/null || true
  echo "$2=$3" >> "$1.tmp"
  mv "$1.tmp" "$1"
  chmod 600 "$1"
}
getenv() { grep -s "^$2=" "$1" | tail -1 | cut -d= -f2- || true; }

# the time zone is the studio's
tz=$(getenv "$studio/.env" TZ)
[ -n "$tz" ] && setenv .env TZ "$tz"

# the drivers token: the studio's if it has one, else a new one for both
mine=$(getenv .env TALAXIA_DQ_TOKEN)
theirs=$(getenv "$studio/.env" TALAXIA_DQ_TOKEN)
if [ -n "$theirs" ]; then
  [ "$mine" = "$theirs" ] || setenv .env TALAXIA_DQ_TOKEN "$theirs"
else
  token=${mine:-$(head -c 32 /dev/urandom | base64 | tr -d '/+=\n' | head -c 40)}
  setenv .env TALAXIA_DQ_TOKEN "$token"
  touch "$studio/.env"
  setenv "$studio/.env" TALAXIA_DQ_TOKEN "$token"
  echo "Gave the studio the drivers token (TALAXIA_DQ_TOKEN); restarting only its server to take it."
  # --no-deps: recreate the server container alone, leaving the studio's database and other services running
  (cd "$studio" && docker compose up -d --no-deps server)
fi

if ! docker network inspect talaxia > /dev/null 2>&1; then
  echo "The studio's network \"talaxia\" does not exist yet: update and start the studio first:" >&2
  echo "  cd $studio && scripts/update.sh" >&2
  exit 1
fi

echo "Building and starting Talaxia Data Quality $(cat VERSION) ($(git describe --tags --always))..."
docker compose up -d --build
docker compose ps
echo
port=$(getenv .env TALAXIA_DQ_PORT)
echo "Done. Open http://$(hostname -I 2>/dev/null | awk '{print $1}'):${port:-8090} and sign in as admin. The first time, the password"
echo "is TALAXIA_DQ_ADMIN_PASSWORD from .env, or the one the server printed: docker compose logs dq-server | grep 'initial admin'"
