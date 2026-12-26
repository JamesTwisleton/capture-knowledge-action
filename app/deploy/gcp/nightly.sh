#!/usr/bin/env bash
# Backs CKA up and copies the backup to the bucket. With --report it only tells Google how old the last
# copy is, which the alert in main.tf watches. So a night fails loudly whatever went wrong: the backup,
# the copy, the timer or the machine.
set -euo pipefail
cd "$(dirname "$0")/../.."   # app/
source deploy/gcp/google.sh
last=/srv/cka/last-backup

if [ "${1:-}" != --report ]; then
  install -d -m 700 /srv/cka/backups
  if [ "${1:-}" = --before-update ]; then
    # Stopped and copied directly, because backup.sh cannot pause a back end that keeps restarting or never started.
    backend=$(docker ps -q --filter label=com.docker.compose.project=cka-production --filter label=com.docker.compose.service=backend)
    backup=/srv/cka/backups/cka-$(date -u +%Y%m%dT%H%M%SZ).tar.gz
    trap 'rm -f $backup.partial; [ -z "$backend" ] || docker start $backend >/dev/null' EXIT   # started again, because the update can still fail
    [ -z "$backend" ] || docker stop -t 60 $backend >/dev/null
    (umask 077 && tar -C /srv/cka -czf $backup.partial db vault)
    scripts/restore.sh --check $backup.partial
    mv $backup.partial $backup
  else
    scripts/backup.sh /srv/cka/backups
    backup=$(ls -t /srv/cka/backups/cka-*.tar.gz | head -1)
  fi
  google -f -o /dev/null -X POST -T "$backup" -H 'Content-Type: application/gzip' \
    "https://storage.googleapis.com/upload/storage/v1/b/$(metadata instance/attributes/cka-bucket)/o?uploadType=media&name=$(basename "$backup")"
  touch $last
fi

# Never backed up counts as very old.
hours=1000
[ ! -e $last ] || hours=$(jq -n "($(date +%s) - $(stat -c %Y $last)) / 3600")
project=$(metadata project/project-id)
google -f -o /dev/null -m 30 -H 'Content-Type: application/json' "https://monitoring.googleapis.com/v3/projects/$project/timeSeries" -d "{
  \"timeSeries\": [{
    \"metric\": {\"type\": \"custom.googleapis.com/cka/hours_since_backup\"},
    \"resource\": {\"type\": \"global\", \"labels\": {\"project_id\": \"$project\"}},
    \"points\": [{\"interval\": {\"endTime\": \"$(date -u +%FT%TZ)\"}, \"value\": {\"doubleValue\": $hours}}]}]}"
