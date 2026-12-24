#!/usr/bin/env bash
# Puts a backup into empty production folders and starts the stack with capture off. It overwrites
# nothing. docs/production-environment.md says what to do before and after.
#
#     ./app/scripts/restore.sh <backup>
#     ./app/scripts/restore.sh --check <backup>      # only: is this file whole?
set -euo pipefail
stop() { printf '%s\n' "$@" >&2; exit 1; }
only_check=""
[ "${1:-}" = --check ] && { only_check=yes; shift; }
[ -f "${1:-}" ] || stop "usage: restore.sh [--check] <backup>"
backup=$(cd "$(dirname "$1")" && pwd)/$(basename "$1")
cd "$(dirname "$0")/.."   # app/

# gzip keeps a checksum of the contents, so this finds a changed byte as well as a missing end.
gzip -t <"$backup" || stop "$backup is damaged or incomplete. Nothing was restored."
# Read to the end, because tar reports a reader that stops early as a failure.
header=$(tar -xzOf "$backup" db/cka.db 2>/dev/null | { head -c 15; cat >/dev/null; }) || true
[ "$header" = "SQLite format 3" ] && tar -tzf "$backup" | grep -x vault/ >/dev/null \
  || stop "$backup does not hold both a database and notes. Nothing was restored."
[ -z "$only_check" ] || exit 0

# The production settings, with capture off from standard input.
compose() {
  docker compose --env-file "${CKA_ENV_FILE:-.env}" -f docker-compose.production.yml -f - "$@" \
    <<<'services: {backend: {environment: {CKA_PROVIDER_CAPTURE: none}}}'
}
project=$(compose config | sed -n 's/^name: //p')
mine=(--filter "label=com.docker.compose.project=$project")
# The queue as well: its events can be newer than the backup, and would be stored and commented on again.
old=$(docker ps -aq "${mine[@]}")
old+=$(docker volume ls -q "${mine[@]}")
[ -z "$old" ] \
  || stop "The old stack, or its queue of waiting events, is still here. Nothing was restored." \
          "This removes both, and no notes: cd \"$PWD\" && docker compose -f docker-compose.production.yml down --volumes"

# Everything of this project's is now ours, so a restore that stops takes it away.
trap 'compose down --volumes >/dev/null 2>&1 || true' EXIT
trap 'stop "Interrupted. The folders may hold part of a backup. Empty them before trying again."' INT TERM HUP
compose build --quiet
compose up --no-start
backend=$(compose ps -aq backend)
image=$(docker inspect -f '{{.Image}}' "$backend")
in_folders() { # as which account, then a command.
  docker run --rm -i --network none --volumes-from "$backend" --user "$1" --entrypoint "$2" "$image" "${@:3}"
}

found=$(in_folders 0 find /data/db /data/vault -mindepth 1 -print -quit)
[ -z "$found" ] || stop "The folders are not empty: they hold $found. Nothing was restored." \
                        "Move them aside and make new ones."
# As root, so that every file keeps the account that owned it.
in_folders 0 tar -C /data -xz --numeric-owner db vault <"$backup" \
  || stop "The copy failed, so the folders hold part of a backup. Empty them before trying again."
# As the account the back end runs as. It would start, and then lose every note after paying for it.
locked=$(in_folders 1000:1000 bash -c 'find /data/db ! -writable 2>/dev/null; [ -w /data/vault ] || echo /data/vault')
[ -z "$locked" ] || stop "Restored but not started, because account 1000 cannot write to:" "$locked" \
                         "Give it the folders with: sudo chown -R 1000:1000 <the db and vault folders>" \
                         "Then start as usual, with CKA_PROVIDER_CAPTURE=none in .env until you have checked the notes."

trap - EXIT INT TERM HUP
compose up -d --wait || stop "Restored, but the stack is not healthy. Its logs say why."
echo "Restored from $backup, with capture off."
echo "Check the notes. Starting the stack as usual turns capture on again, and meetings since the backup"
echo "are then captured, paid for and commented on a second time."
