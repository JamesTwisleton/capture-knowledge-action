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
  scripts/backup.sh /srv/cka/backups
  backup=$(ls -t /srv/cka/backups/cka-*.tar.gz | head -1)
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
