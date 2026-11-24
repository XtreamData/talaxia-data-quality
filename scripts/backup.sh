#!/usr/bin/env bash
# Copies Data Quality's newest backup of dq.db (made each day at 02:30 UTC, at start, and by Administration > Settings >
# Back up now) and its key for stored passwords out of the container, into ./backups (or the folder given).
#
#   scripts/backup.sh [folder]
#
# Without the key (secret.key, or TALAXIA_DQ_SECRET_KEY in .env) the connections' passwords in a backup cannot be read.
set -euo pipefail
cd "$(dirname "$0")/.."
out=${1:-./backups}
mkdir -p "$out"
newest=$(docker compose exec -T dq-server sh -c 'ls -1 /var/lib/talaxia-dq/backups 2>/dev/null | grep "^dq-.*\.db$" | tail -1' | tr -d '\r')
if [ -z "$newest" ]; then
  echo "There is no backup yet: make one in Administration > Settings > Back up now." >&2
  exit 1
fi
docker compose cp "dq-server:/var/lib/talaxia-dq/backups/$newest" "$out/$newest"
if docker compose exec -T dq-server test -f /var/lib/talaxia-dq/secret.key; then
  docker compose cp dq-server:/var/lib/talaxia-dq/secret.key "$out/secret.key"
  chmod 600 "$out/secret.key"
fi
echo "Copied $newest to $out (with secret.key when there is one). To restore: stop Data Quality, put the file in the"
echo "volume as dq.db (docker compose cp), and start it again."
