# What the machine does each time it starts: prepare the disk and Docker, get the version of CKA that
# the settings name, and hand over to that version's apply.sh. Google runs it as root, after google.sh.
#
# Its output can be read in the browser ("Serial port 1"), so it must never print a setting or a key.
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
say() { echo "CKA: $*"; }
trap 'say "stopped by an error at line $LINENO of the startup script. Whatever ran before still runs."' ERR

# --- the data disk, and Docker on it ----------------------------------------------------

disk=/dev/disk/by-id/google-cka-data
[ -b "$disk" ] || { say "the data disk is not attached"; exit 1; }
# Only a disk that was never written to starts with nothing but zeros.
if cmp -s -n 1048576 "$disk" /dev/zero; then mkfs.ext4 -q "$disk"; fi
grep -q /srv/cka /etc/fstab || echo "$disk /srv/cka ext4 defaults,nofail 0 2" >>/etc/fstab
mkdir -p /srv/cka
mountpoint -q /srv/cka || mount /srv/cka

# Before Docker is installed, which starts it. Its folder is on the disk because waiting events are in it.
mkdir -p /etc/docker /etc/systemd/system/docker.service.d
cat >/etc/docker/daemon.json <<'JSON'
{"data-root": "/srv/cka/docker", "log-driver": "json-file", "log-opts": {"max-size": "10m", "max-file": "5"}}
JSON
# The rule: no container may ask Google for the machine's own account, which can read every key and backup.
# Port 53 is Google's name server, at the same address.
cat >/etc/systemd/system/docker.service.d/cka.conf <<'UNIT'
[Unit]
RequiresMountsFor=/srv/cka
[Service]
ExecStartPost=/bin/sh -c 'r="DOCKER-USER -d 169.254.169.254 -p tcp ! --dport 53 -j REJECT"; iptables -w -C $r 2>/dev/null || iptables -w -I $r'
UNIT
systemctl daemon-reload
if ! command -v docker >/dev/null || ! command -v jq >/dev/null; then
  say "installing Docker"
  apt-get -qq update
  apt-get -qq install -y docker.io docker-cli docker-compose docker-buildx git iptables jq unattended-upgrades >/dev/null
fi

# --- the version of CKA -----------------------------------------------------------------

umask 077   # the settings
settings=/srv/cka/settings
secret cka-settings $settings.new || {
  [ $? = 2 ] || exit 1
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
running=$(cat /srv/cka/running 2>/dev/null || true)
if [ -n "$running" ] && [ "$running" != "$wanted" ]; then
  say "making a backup before the update"
  systemctl start cka-backup || { say "the backup failed, so CKA was not updated"; exit 1; }
fi
git -C $code checkout -q --detach "$wanted"
trap - ERR
exec $code/app/deploy/gcp/apply.sh
