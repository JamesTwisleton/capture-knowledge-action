#!/usr/bin/env bash
# Copies the production stack's notes and database into one file, and deletes copies 14 days old.
# docs/production-environment.md says how to run it every night, and who can read the result.
#
#     ./app/scripts/backup.sh [folder]        # default: app/data/backups
#
# The back end is paused while it copies, so that the two belong together. With a database older or
# newer than its notes, CKA would capture meetings again and pay for them again.
set -euo pipefail
umask 077   # transcripts: no other account on this machine may read them
folder=${1:-$(dirname "$0")/../data/backups}
# A folder you name must exist: on a disk that is not mounted it does not, and must not be made up.
[ -n "${1:-}" ] || mkdir -p "$folder"
folder=$(cd "$folder" && pwd -P)   # -P, because find does not look behind a symlink
cd "$(dirname "$0")/.."   # app/

backend=$(docker compose --env-file "${CKA_ENV_FILE:-.env}" -f docker-compose.production.yml ps -aq backend)
[ -n "$backend" ] || { echo "There is no production back end here to back up." >&2; exit 1; }

archive=$folder/cka-$(date -u +%Y%m%dT%H%M%SZ).tar.gz
partial=$archive.$$.partial   # $$, or a second backup in the same second would remove the first one's
paused=""
resume() { [ -z "$paused" ] || docker unpause "$backend" >/dev/null; paused=""; }
trap 'rm -f "$partial" || true; resume' EXIT
trap 'exit 1' INT TERM HUP

# One that has stopped writes nothing, so it can be copied as it is. One that never ran may be a
# restore under way, and is refused because it cannot be paused.
if [ "$(docker inspect -f '{{.State.Status}}' "$backend")" != exited ]; then
  paused=yes   # before it is, so that a signal in between is covered
  docker pause "$backend" >/dev/null || {
    paused=""
    echo "If it keeps restarting, stop it and try again. If it is paused and no other backup is running:" \
      "docker unpause $backend" >&2
    exit 1
  }
fi
# From the container's own folders, wherever they are, and as root, because they are not yours.
# The image carries Compose's labels, and without the empty one this container would pass for a back end.
# No log, because Docker would write the whole backup to it. Only these two folders: certificates and .env must not be in a file that is copied elsewhere.
docker run --rm --log-driver none --network none --user 0 --volumes-from "$backend:ro" \
  --label com.docker.compose.project= --entrypoint tar "$(docker inspect -f '{{.Image}}' "$backend")" \
  -C /data -cz db vault >"$partial"
resume

scripts/restore.sh --check "$partial"
mv "$partial" "$archive"
# For the metric with the time of the last good backup. One that has stopped cannot be told.
docker exec "$backend" touch /data/db/cka.db.backed-up || echo "The backup is good, but CKA does not know of it." >&2
# Only after a good one, so that failing backups never delete the last that worked. An hour short of
# 14 days, so that one is gone on the 14th night and not the 15th. The last * is for one cut off.
find "$folder" -maxdepth 1 -type f -name 'cka-*T*Z.tar.gz*' -mmin +$((14 * 24 * 60 - 60)) -delete
echo "Backed up to $archive"
