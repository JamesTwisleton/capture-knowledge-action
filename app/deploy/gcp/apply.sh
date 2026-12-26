#!/usr/bin/env bash
# Starts this version of CKA with the settings and keys in Secret Manager, and the nightly backup.
# boot.sh runs it, as root, each time the machine starts.
set -euo pipefail
cd "$(dirname "$0")/../.."   # app/
source deploy/gcp/google.sh
umask 077
say() { echo "CKA: $*"; }
trap 'say "stopped by an error at line $LINENO of apply.sh"' ERR

# All of them or none, so that a failure leaves the keys in use as they are.
rm -rf /srv/cka/keys.new && mkdir /srv/cka/keys.new
keys=$(metadata instance/attributes/cka-keys)
for key in $keys; do
  secret "${key//./-}" "/srv/cka/keys.new/$key" || [ $? = 2 ] || { say "could not read the keys, so nothing was changed"; exit 1; }
done
# Account 1000 is the one the containers run as.
chown -R 1000:1000 /srv/cka/keys.new
rm -rf /srv/cka/keys && mv /srv/cka/keys.new /srv/cka/keys
install -d -o 1000 -g 1000 -m 755 /srv/cka/{db,vault,caddy}

{ cat /srv/cka/settings
  echo
  echo "CKA_HOSTNAME=$(metadata instance/attributes/cka-hostname)"
  echo "CKA_DATA_FOLDER=/srv/cka"
  echo "CKA_KEYS_FOLDER=/srv/cka/keys"
} >.env

compose() { docker compose -f docker-compose.production.yml "$@"; }
# Compose's own message would show the line.
compose config -q 2>/dev/null || { say "the settings cannot be read, so nothing was started. Look for a line that is not NAME=value"; exit 1; }

install -m 644 deploy/gcp/units/* /etc/systemd/system/
systemctl daemon-reload

say "starting version $(git rev-parse --short HEAD). The first time takes about ten minutes"
git rev-parse HEAD >/srv/cka/version
before=$(compose ps -aq backend)
if ! compose --progress quiet up -d --build --force-recreate --wait; then
  # Only a new back end's, and only the reason: an older one's log can name meetings.
  reason="" now=$(compose ps -aq backend)
  if [ "$now" != "$before" ] && ! compose ps backend --format '{{.Health}}' | grep -qx healthy; then
    reason=$(compose logs --no-color backend 2>&1 | grep -o 'Caused by: .*' | tail -1 | cut -c1-400 || true)
  fi
  say "CKA did not start. ${reason:-The reason is above.}"
  exit 1
fi
docker image prune -f >/dev/null || true
docker builder prune -f --keep-storage 5GB >/dev/null || true
[ -e /srv/cka/last-backup ] || systemctl start cka-backup || say "the first backup failed"
say "ready at https://$(metadata instance/attributes/cka-hostname)"
