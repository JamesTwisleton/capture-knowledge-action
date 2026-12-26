#!/usr/bin/env bash
# Proves what app/deploy/gcp does without a Google account: what Terraform would create, and that the
# machine's own startup script turns a bare Debian into a running CKA that is backed up every night. CI
# runs this on every push; so can you:
#
#     ./app/scripts/verify-gcp.sh
#
# What JUnit cannot see: any of it. The machine is a container running systemd and its own Docker, and
# Google is a stand-in (deploy/gcp/tests/machine). It publishes no port, reads neither .env nor data/, and
# removes all it makes. New to bash? scripts/tests/lib.sh explains the idioms.
set -Eeuo pipefail   # -E: the ERR trap below also covers functions
cd "$(dirname "$0")/.."   # app/
source scripts/tests/lib.sh
FAILURES=0
WORK=$(mktemp -d)
MACHINE=cka-gcp-check
cleanup() {
  on sh -c 'losetup -d $(losetup -nO NAME -j /disk/disk.img)' >/dev/null 2>&1 || true   # or the host keeps them
  docker rm -fv $MACHINE >/dev/null 2>&1 || true
  docker volume rm $MACHINE >/dev/null 2>&1 || true
  docker rmi $MACHINE $MACHINE-backend $MACHINE-frontend >/dev/null 2>&1 || true
  rm -rf "$WORK"
}
on() { docker exec -i $MACHINE "$@"; }
trap cleanup EXIT
trap 'echo "stopped at line $LINENO: $BASH_COMMAND"' ERR
has() { grep "$@" >/dev/null; }   # not grep -q: see verify-production.sh

# --- what Terraform would create --------------------------------------------------------

mkdir -p "$WORK/terraform/tests" && cp deploy/gcp/*.tf deploy/gcp/*.sh deploy/gcp/.terraform.lock.hcl "$WORK/terraform" && cp deploy/gcp/tests/*.hcl "$WORK/terraform/tests"
terraform() { docker run --rm -u "$(id -u)" -e HOME=/tmp -v "$WORK/terraform:/t" -w /t "hashicorp/terraform:$1" "${@:2}"; }
# The version Infrastructure Manager runs, and then a newer one, because 1.5 has no tests.
terraform 1.5.7 init -input=false -lockfile=readonly >"$WORK/terraform.log" 2>&1 && terraform 1.5.7 validate >>"$WORK/terraform.log" 2>&1 \
  && terraform 1.5.7 fmt -check >>"$WORK/terraform.log" 2>&1 \
  && pass "the files are valid for the Terraform that Google runs" || fail "Terraform: $(cat "$WORK/terraform.log")"
terraform 1.16.5 test >"$WORK/terraform.log" 2>&1 \
  && pass "the web reaches ports 80 and 443, backups are kept 14 days, and both alerts are emailed" || fail "Terraform: $(cat "$WORK/terraform.log")"

# --- a bare machine ---------------------------------------------------------------------

echo "Building CKA and a bare machine…"
for image in backend frontend; do docker build -q -t $MACHINE-$image -f $image/Dockerfile.production $image >/dev/null; done
docker build -q -t $MACHINE deploy/gcp/tests/machine >/dev/null
docker volume create $MACHINE >/dev/null
docker run -d --name $MACHINE --privileged --cgroupns private --tmpfs /run --tmpfs /run/lock -v $MACHINE:/disk \
  $(printf -- '--add-host %s:169.254.169.254 ' {metadata.google.internal,{secretmanager,storage,monitoring}.googleapis.com}) $MACHINE >/dev/null
# Not just anything at that address: GitHub's own machines have a real cloud there until the made-up one takes over.
google_answers() { on curl -s -m 5 -H 'Metadata-Flavor: Google' http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token | has the-machines-token; }
wait_for 60 google_answers || { fail "the made-up Google did not start: $(on journalctl -u google --no-pager | tail -5)"; exit 1; }

# This code, except that the images are not built a second time on a machine with no downloads.
mkdir "$WORK/code" && git ls-files -co --exclude-standard | tar -cT - | tar -xC "$WORK/code"
for image in backend frontend; do echo "FROM $MACHINE-$image" >"$WORK/code/$image/Dockerfile.production"; done
COPYFILE_DISABLE=1 tar --no-xattrs -cC "$WORK/code" . | on sh -c 'mkdir -p /code/app && tar -xC /code/app --no-same-owner'

given() { on sh -c "cat >/google/state/$1"; }   # where in the made-up Google; the value is standard input
printf made-up | given metadata/project-id
printf made-up-bucket | given metadata/cka-bucket
printf cka.localhost | given metadata/cka-hostname   # Caddy signs *.localhost itself
printf file:///code | given metadata/cka-repository
sed -n '/keys = toset/,/])/s/^ *"\(.*\)",$/\1/p' deploy/gcp/main.tf | xargs printf '%s ' | given metadata/cka-keys
{ echo '#!/bin/bash'; cat deploy/gcp/google.sh deploy/gcp/boot.sh; } | on sh -c 'cat >/startup && chmod +x /startup'   # as main.tf joins them
starts() { on /startup >"$WORK/output" 2>&1; }

starts && has 'waiting for its settings' <"$WORK/output" && [ -z "$(on docker ps -q)" ] \
  && pass "a new machine installs Docker, then says it is waiting for its settings" \
  || { fail "the first start: $(tail -20 "$WORK/output")"; exit 1; }

# --- settings and keys typed in the browser ---------------------------------------------

on sh -c 'cd /code && git init -qb main && git config --global user.email check@example.test && git config --global user.name check && git add -A && git commit -qm one'
other_images=$(sed -n 's/^ *image: //p' docker-compose.production.yml)
for image in $other_images; do docker image inspect "$image" >/dev/null 2>&1 || docker pull -q "$image" >/dev/null; done
docker save $MACHINE-backend $MACHINE-frontend $other_images | on docker load >/dev/null
settings() { # the version, then further lines
  printf '%s\r\n' "CKA_VERSION=$1" "${@:2}" SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_CLIENT_ID=typed-in-the-browser \
    SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_SCOPE=openid,email \
    SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_AUTHORIZATION_GRANT_TYPE=authorization_code \
    'SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_REDIRECT_URI={baseUrl}/login/oauth2/code/{registrationId}' \
    SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_COMPANY_AUTHORIZATION_URI=https://identity.invalid/authorize \
    SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_COMPANY_TOKEN_URI=https://identity.invalid/token \
    SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_COMPANY_JWK_SET_URI=https://identity.invalid/keys \
    SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_COMPANY_USER_NAME_ATTRIBUTE=email | given secrets/cka-settings
}
settings main
echo a-secret-key | given secrets/spring-security-oauth2-client-registration-company-client-secret
echo a-secret-key | given secrets/cka-llm-api-key

starts && has 'ready at https://cka.localhost' <"$WORK/output" || { fail "it did not start: $(tail -20 "$WORK/output")"; exit 1; }
site() { on curl -sk -m 10 "https://cka.localhost$1" -i; }
site /actuator/health | has '"UP"' && site /oauth2/authorization/company | has 'client_id=typed-in-the-browser&' \
  && pass "with its settings it starts CKA, and sign-in goes to the identity provider they name" || fail "CKA does not answer as set up"
keys() { on sh -c 'cd /srv/cka/keys && stat -c "%n %u %a %s" *'; }
two_keys="cka.llm.api-key 1000 600 12
spring.security.oauth2.client.registration.company.client-secret 1000 600 12"
[ "$(keys)" = "$two_keys" ] \
  && pass "a key becomes a file only CKA's account can read, without a line end; one with no value is left out" || fail "the keys: $(keys)"
! has -e a-secret-key -e typed-in-the-browser <"$WORK/output" && pass "what the browser shows of the start holds no key or setting" || fail "the output shows a key or a setting"

in_a_container() { on docker exec cka-production-backend-1 timeout 5 bash -c 'exec 3<>/dev/tcp/169.254.169.254/80' 2>/dev/null; }
on iptables -F DOCKER-USER && on iptables -A DOCKER-USER -j RETURN
in_a_container || fail "a container cannot reach Google even without the rule, so the next check proves nothing"
on systemctl restart docker
healthy_again() { site /actuator/health | has '"UP"'; }
wait_for 120 healthy_again || fail "CKA did not come back with Docker"
! in_a_container && on curl -fsS -H 'Metadata-Flavor: Google' http://metadata.google.internal/computeMetadata/v1/project/project-id >/dev/null \
  && pass "no container can ask Google for the machine's account, which reads every key and backup" || fail "a container can become the machine"

# --- every night ------------------------------------------------------------------------

bucket() { on ls /google/state/bucket; }
reported() { on tail -1 /google/state/reports | python3 -Ic 'import json, sys; print(int(json.load(sys.stdin)["timeSeries"][0]["points"][0]["value"]["doubleValue"]))'; }
[ "$(bucket | wc -l)" -eq 1 ] && on /opt/cka/app/scripts/restore.sh --check "/google/state/bucket/$(bucket)" && [ "$(reported)" = 0 ] \
  && pass "the first backup reaches the bucket whole, and Google is told" || fail "the bucket holds: $(bucket)"
[ "$(on systemctl is-active cka-backup.timer cka-report.timer | sort -u)" = active ] \
  && on systemctl show -p TimersCalendar cka-backup.timer | has '02:00:00 UTC' && on systemctl show -p TimersCalendar cka-report.timer | has -F '*-*-* *:30:00' \
  && pass "the backup is set for every night, and the report for every hour" || fail "a timer is off: $(on systemctl list-timers --no-pager)"
on touch /google/state/broken/storage.googleapis.com
! on systemctl start cka-backup 2>/dev/null && on touch -d '27 hours ago' /srv/cka/last-backup && on systemctl start cka-report && [ "$(reported)" = 27 ] \
  && pass "a night whose copy fails counts as no backup, so the reported hours go on" || fail "after a failed night it reported $(reported)"

# --- a new version, and trouble ---------------------------------------------------------

on sh -c 'echo kept >/srv/cka/vault/note.md && cd /code && git commit -q --allow-empty -m two && git tag two'
version() { on git -C /opt/cka log -1 --format=%s; }
settings two
! starts && has 'so CKA was not updated' <"$WORK/output" && [ "$(version)" = one ] && wait_for 120 healthy_again \
  && pass "an update waits for a backup, and without one the old version stays" || fail "after a failed backup it is on version $(version)"
on rm /google/state/broken/storage.googleapis.com
starts && [ "$(version)" = two ] && [ "$(bucket | wc -l)" -eq 2 ] && on grep -q kept /srv/cka/vault/note.md && healthy_again \
  && pass "with one it is updated, and the notes stay" || fail "the update: $(tail -5 "$WORK/output")"

on truncate -s 14G /disk/disk.img
docker restart $MACHINE >/dev/null
wait_for 60 google_answers && on touch -d '2 days ago' /var/lib/systemd/timers/stamp-cka-backup.timer
three_backups() { [ "$(bucket | wc -l)" -eq 3 ]; }
starts && healthy_again && on grep -q kept /srv/cka/vault/note.md && wait_for 60 three_backups \
  && pass "after the machine is stopped and started CKA is back, and makes the backup it missed" || fail "after a restart: $(tail -5 "$WORK/output"; bucket)"
[ "$(on df --output=size -BG /srv/cka | tail -1 | tr -dc 0-9)" -gt 12 ] && pass "a disk made larger is used" || fail "the disk is still $(on df -h /srv/cka | tail -1)"

# "three" cannot start.
on sh -c 'cd /code && git checkout -qb three && git rm -q app/Caddyfile && git commit -qm three && git checkout -q main'
settings three
! starts && has "CKA: CKA did not start" <"$WORK/output" || fail "a version without its Caddyfile: $(tail -5 "$WORK/output")"
before=$(bucket | wc -l)
settings two
starts && healthy_again && [ "$(version)" = two ] && [ "$(bucket | wc -l)" -eq $((before + 1)) ] \
  && pass "a version that did not start can be changed for one that does, after a backup" || fail "after a bad version: $(tail -5 "$WORK/output")"

settings main 'pasted without a name'   # an update as well, which stops CKA for its backup
! starts && has 'Look for a line' <"$WORK/output" && ! has 'pasted without' <"$WORK/output" && wait_for 120 healthy_again \
  && pass "a line that is no setting is refused without showing it, and CKA runs again" || fail "a bad line: $(tail -5 "$WORK/output")"
settings two CKA_PROVIDER_WORKITEM=github GITHUB_ISSUES_REPOSITORY=owner/name
! starts && has 'CKA: CKA did not start. Caused by: .*token' <"$WORK/output" \
  && pass "a provider that is on without its key stops CKA, and the reason can be read in the browser" || fail "without a key: $(tail -5 "$WORK/output")"
settings two
starts || fail "it did not start again: $(tail -5 "$WORK/output")"

on rm /google/state/secrets/cka-llm-api-key
starts && [ "$(keys)" = "${two_keys#*$'\n'}" ] && pass "a key that is switched off in the browser is gone from the machine" || fail "the keys: $(keys)"
on touch /google/state/broken/secretmanager.googleapis.com
! starts && [ "$(keys)" = "${two_keys#*$'\n'}" ] && healthy_again \
  && pass "if Secret Manager does not answer, CKA keeps running as it was" || fail "without Secret Manager: $(tail -3 "$WORK/output")"
on rm /google/state/broken/secretmanager.googleapis.com
on touch /google/state/broken/cka-jev-api-key
! starts && has 'could not read the keys' <"$WORK/output" && [ "$(keys)" = "${two_keys#*$'\n'}" ] \
  && pass "if one key cannot be read, the others stay as they are" || fail "with one key refused: $(keys; tail -3 "$WORK/output")"
on rm /google/state/broken/cka-jev-api-key
on bash -c 'source /opt/cka/app/deploy/gcp/google.sh; secret cka-settings /no/such/folder 2>/dev/null; [ $? = 1 ]' \
  && pass "a key that cannot be written, as on a full disk, is a failure and not a success" || fail "a key that was not written counts as read"

# The commands docs/google-cloud.md gives for a restore.
on sh -c 'rm /srv/cka/vault/note.md && echo later >/srv/cka/vault/later.md'
sed -n '/<!-- restore/,/<!-- end/{/^```/d;/^<!--/d;p;}' ../docs/google-cloud.md >"$WORK/restore"
sed -i.bak 's/^version=.*/version=main/' "$WORK/restore"
grep -q '^version=main$' "$WORK/restore" && on bash -e <"$WORK/restore" >"$WORK/output" 2>&1 && [ "$(version)" = one ] && on grep -q kept /srv/cka/vault/note.md && ! on test -e /srv/cka/vault/later.md && healthy_again \
  && pass "the guide's commands put the newest backup back, and an older version with it" || fail "the restore: $(tail -8 "$WORK/output")"

echo
[ "$FAILURES" -eq 0 ] && { echo "Google Cloud deployment verified."; exit 0; }
echo "$FAILURES checks failed."
exit 1
