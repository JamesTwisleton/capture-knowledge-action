# What the machine does each time it starts: prepare the disk and Docker, get the version of CKA that
# the settings name, and hand over to that version's apply.sh. Google runs it as root, after google.sh.
#
# Its output can be read in the browser ("Serial port 1"), so it must never print a key.
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
say() { echo "CKA: $*"; }
trap 'say "stopped by an error at line $LINENO of the startup script"' ERR
# Last, whatever happened: a backup that was missed while the machine was stopped then starts at once,
# and must not meet containers that are being replaced.
trap 'systemctl start cka-backup.timer cka-report.timer 2>/dev/null || true' EXIT

# --- the data disk, and Docker on it ----------------------------------------------------

disk=/dev/disk/by-id/google-cka-data
[ -b "$disk" ] || { say "the data disk is not attached"; exit 1; }
# Only a disk that was never written to starts with nothing but zeros.
if cmp -s -n 1048576 "$disk" /dev/zero; then mkfs.ext4 -q "$disk"; fi
mkdir -p /srv/cka
mountpoint -q /srv/cka || mount "$disk" /srv/cka
resize2fs "$disk" >/dev/null 2>&1 || say "the disk could not be grown"   # does nothing unless somebody has made the disk larger

# Before Docker is installed, which starts it. Its folder is on the disk because waiting events are in it.
mkdir -p /etc/docker /etc/systemd/system/docker.service.d
cat >/etc/docker/daemon.json <<'JSON'
{"data-root": "/srv/cka/docker", "log-driver": "json-file", "log-opts": {"max-size": "10m", "max-file": "5"}}
JSON
# The rule: no container may ask Google for the machine's own account, which can read every key and backup.
# Port 53 is Google's name server, at the same address. It is there before Docker, which starts the containers
# itself and leaves this list as it finds it.
cat >/etc/systemd/system/docker.service.d/cka.conf <<'UNIT'
[Service]
ExecStartPre=/bin/sh -c 'iptables -w -N DOCKER-USER 2>/dev/null; r="DOCKER-USER -d 169.254.169.254 -p tcp ! --dport 53 -j REJECT"; iptables -w -C $r 2>/dev/null || iptables -w -I $r'
UNIT
systemctl daemon-reload
if ! docker compose version >/dev/null 2>&1 || ! command -v git jq iptables >/dev/null; then
  say "installing Docker"
  dpkg --configure -a >/dev/null   # finishes an installation that was cut off
  # Again if it fails, because a new machine may be installing its own updates.
  tries=0
  until apt-get -qq update && apt-get -qq install -y docker.io docker-cli docker-compose docker-buildx git iptables jq unattended-upgrades >/dev/null; do
    [ $((tries += 1)) -lt 10 ] || { say "could not install Docker"; exit 1; }
    sleep 30
  done
fi
# Started here and not by itself, so never before its disk is there. CKA's containers start with it.
systemctl disable -q docker.service docker.socket
systemctl start docker

# --- the version of CKA -----------------------------------------------------------------

umask 077   # the settings
settings=/srv/cka/settings
secret cka-settings $settings.new || {
  [ $? = 2 ] || { say "could not get the settings, so nothing was changed"; exit 1; }
  say "it is waiting for its settings: add them to the secret cka-settings, then stop and start this machine"
  exit 0
}
mv $settings.new $settings
umask 022   # the containers' account has to read some of the code
version=$(sed -n 's/^CKA_VERSION=//p' $settings | tail -1)
[ -n "$version" ] || { say "the settings have no line CKA_VERSION=<a version, or a commit>"; exit 1; }

code=/opt/cka
[ -d $code/.git ] || git clone -q "$(metadata instance/attributes/cka-repository)" $code
git -C $code fetch -q --tags origin || say "could not ask for newer versions"
wanted=$(git -C $code rev-parse -q --verify "origin/$version^{commit}" || git -C $code rev-parse -q --verify "$version^{commit}") \
  || { say "there is no version called $version"; exit 1; }
git -C $code cat-file -e "$wanted:app/deploy/gcp/apply.sh" 2>/dev/null || { say "version $version is too old to run on Google Cloud"; exit 1; }
# Whether or not the last version worked: an update can change the database.
if [ -s /srv/cka/db/cka.db ] && [ "$(cat /srv/cka/version 2>/dev/null)" != "$wanted" ]; then
  say "making a backup before the update"
  $code/app/deploy/gcp/nightly.sh --before-update >/dev/null || { say "the backup failed, so CKA was not updated"; exit 1; }
fi
git -C $code checkout -q --detach "$wanted"
$code/app/deploy/gcp/apply.sh || exit 1   # it has said why
