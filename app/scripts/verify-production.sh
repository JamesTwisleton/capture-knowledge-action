#!/usr/bin/env bash
# Proves that the production images and docker-compose.production.yml do what T27 promises. CI runs
# this on every push; so can you, beside a running development stack:
#
#     ./app/scripts/verify-production.sh
#
# What JUnit cannot see: what is inside the images, who the processes run as, which ports the host
# publishes, and whether the data outlives the containers. It is not part of verify-acceptance.sh
# because that one drives the development stack, and neither needs the other.
#
# It is its own Compose project with its own folder and loopback ports, and removes all of it. It
# reads neither .env nor data/. New to bash? scripts/tests/lib.sh explains the idioms.
set -euo pipefail
cd "$(dirname "$0")/.."   # app/
source scripts/tests/lib.sh
FAILURES=0

WORK=$(mktemp -d)
# Caddy signs *.localhost itself, so this is real HTTPS with no public name.
HOST=cka.localhost
HTTPS_PORT="${CKA_CHECK_HTTPS_PORT:-18443}"
HTTP_PORT="${CKA_CHECK_HTTP_PORT:-18080}"

# The identity provider is made up. Until T26's sign-in is merged nothing reads it; from then on
# production refuses to start without one. Naming each address stops Spring looking it up.
cat >"$WORK/env" <<ENV
CKA_ENV_FILE=$WORK/env
CKA_HOSTNAME=$HOST
CKA_HTTP_PORT=127.0.0.1:$HTTP_PORT
CKA_HTTPS_PORT=127.0.0.1:$HTTPS_PORT
CKA_DATA_FOLDER=$WORK/data
RABBITMQ_USER=check
RABBITMQ_PASS=made-up-for-this-check
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_CLIENT_ID=check
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_CLIENT_SECRET=made-up-for-this-check
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_SCOPE=openid,email
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_AUTHORIZATION_GRANT_TYPE=authorization_code
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_REDIRECT_URI={baseUrl}/login/oauth2/code/{registrationId}
SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_COMPANY_AUTHORIZATION_URI=https://identity.invalid/authorize
SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_COMPANY_TOKEN_URI=https://identity.invalid/token
SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_COMPANY_JWK_SET_URI=https://identity.invalid/keys
SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_COMPANY_USER_NAME_ATTRIBUTE=email
ENV

# grep -q stops reading at the first match, which pipefail can report as the writer failing.
has() { grep "$@" >/dev/null; }
compose() { docker compose --env-file "$WORK/env" -p cka-production-check -f docker-compose.production.yml "$@"; }
inside() { compose exec -T "$@"; }
# As root in a container, because the folders belong to the containers' account and not to yours.
as_root() { docker run --rm -v "$WORK:/work" alpine:3 sh -c "$1"; }

cleanup() {
  compose down -v --rmi local >/dev/null 2>&1 || true
  as_root 'rm -rf /work/data' || true
  rm -rf "$WORK"
}
trap cleanup EXIT

start() {
  compose up -d --wait >"$WORK/up.log" 2>&1 && return 0
  cat "$WORK/up.log"; compose ps -a; compose logs --tail=40 --no-color
  fail "the production stack did not start"; exit 1
}

echo "Building the production images…"
compose build >"$WORK/build.log" 2>&1 || { tail -40 "$WORK/build.log"; fail "the images do not build"; exit 1; }

# Before the folders exist, so that Docker has the chance to create one as root.
! compose create backend >/dev/null 2>&1 && [ ! -e "$WORK/data" ] \
  && pass "a missing data folder is refused, not created as root" \
  || fail "a missing data folder was created, and CKA would not be able to write to it"

# The two commands the documentation gives.
as_root 'mkdir -p /work/data/db /work/data/vault /work/data/caddy && chown -R 1000:1000 /work/data'
echo "Starting them…"
start

# --- one address, over HTTPS ------------------------------------------------------------

ca() { inside caddy cat /data/caddy/pki/authorities/local/root.crt; }
ca >"$WORK/ca.crt" || fail "Caddy has no certificate authority, so it is not serving HTTPS"
# Asks for https://cka.localhost as a browser would, on whichever port this check published.
site() { curl -sS -m 10 --cacert "$WORK/ca.crt" --connect-to "$HOST:443:127.0.0.1:$HTTPS_PORT" "https://$HOST$1"; }

site /actuator/health | has '"UP"' \
  && pass "the back end answers over HTTPS, with a certificate that verifies" \
  || fail "no healthy back end at https://$HOST/actuator/health"
site / | has '<h1>Capture-Knowledge-Action</h1>' \
  && pass "the front end answers at the same address" \
  || fail "no front end at https://$HOST/"

redirect=$(curl -sS -m 10 -o /dev/null -w '%{redirect_url}' -H "Host: $HOST" "http://127.0.0.1:$HTTP_PORT/" || true)
[ "$redirect" = "https://$HOST/" ] \
  && pass "plain HTTP is sent to HTTPS" \
  || fail "plain HTTP went to '$redirect'"

# Only the front end's pages, its 404 included, load anything from /_next/.
from_front_end() { site "$1" | has '/_next/'; }
wrong=""
for path in /api/captures/unstored /login /login/oauth2/code/company /logout /oauth2/authorization/company /default-ui.css; do
  page=$(site "$path") && ! has '/_next/' <<<"$page" || wrong="$wrong $path"
done
[ -z "$wrong" ] && pass "the API and sign-in paths reach the back end" || fail "not answered by the back end:$wrong"
wrong=""
for path in /actuator /actuator/flyway; do
  from_front_end "$path" || wrong="$wrong $path"
done
[ -z "$wrong" ] && pass "Actuator is not public beyond health" || fail "reached the back end:$wrong"

# A real browser, because the address the front end calls is fixed when its image is built and only
# JavaScript uses it.
BROWSER=""
for candidate in google-chrome chromium "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"; do
  command -v "$candidate" >/dev/null 2>&1 && { BROWSER="$candidate"; break; }
done
[ -n "$BROWSER" ] || fail "no Chrome or Chromium found"
connected() {
  "$BROWSER" --headless --disable-gpu --no-sandbox --disable-dev-shm-usage --no-first-run \
    --user-data-dir="$WORK/browser" --ignore-certificate-errors \
    --host-resolver-rules="MAP $HOST:443 127.0.0.1:$HTTPS_PORT" \
    --virtual-time-budget=4000 --dump-dom "https://$HOST/" 2>/dev/null | has 'data-connection-state="connected"'
}
wait_for 30 connected \
  && pass "in a browser, the page reaches the back end" \
  || fail "in a browser, the page cannot reach the back end"

# --- what is in the images, and how they run --------------------------------------------

# jrt-fs.jar is part of the Java runtime.
found=$(inside -u 0 backend find / -xdev \( -name '*.jar' -o -name '*.java' -o -name pom.xml -o -name 'mvn*' \
  -o -name javac -o -name jdb -o -name 'libjdwp*' \) ! -name jrt-fs.jar)
[ "$found" = /app/cka.jar ] \
  && pass "the back end image holds one jar: no Maven, source, compiler or debugger" \
  || fail "the back end image holds: $found"
found=$(inside -u 0 frontend find /app \( -name '*.tsx' -o -name '*.ts' -o -name next.config.mjs \))
[ -z "$found" ] && pass "the front end image holds no source" || fail "the front end image holds: $found"

# Ports in state 0A (listening), in hexadecimal. 0B00007F is Docker's own name server.
listening() { inside "$1" cat /proc/net/tcp /proc/net/tcp6 | awk '$4 == "0A" && $2 !~ /^0B00007F/ {sub(/.*:/, "", $2); print $2}' | sort -u; }
[ "$(listening backend) $(listening frontend)" = "1F90 0BB8" ] \
  && pass "they listen on 8080 and 3000 only, so no debugger is open" \
  || fail "listening: back end $(listening backend), front end $(listening frontend)"

for service in caddy backend frontend event-bus; do
  uid=$(inside "$service" awk '/^Uid:/ {print $3}' /proc/1/status)
  [ "$uid" != 0 ] && pass "$service runs as user $uid, not root" || fail "$service runs as root"
done

published=$(docker ps --filter label=com.docker.compose.project=cka-production-check --format '{{.Label "com.docker.compose.service"}} {{.Ports}}' | grep -e '->' || true)
[ "$published" = "caddy 443/udp, 2019/tcp, 127.0.0.1:$HTTP_PORT->80/tcp, 127.0.0.1:$HTTPS_PORT->443/tcp" ] \
  && pass "only Caddy publishes ports: 80 and 443" \
  || fail "published: $published"

compose logs backend | has 'profile is active: "production"' \
  && pass "the back end uses the production profile" \
  || fail "the production profile is off, and with it T26's refusal of the local account"
! inside frontend env | has made-up-for-this-check \
  && pass "the front end is given no credentials" \
  || fail "the front end was given a credential from the environment file"

# --- the data outlives the containers ---------------------------------------------------

# CKA writes a note when a summary arrives, so send one. The image has RabbitMQ's management API
# switched off; it is switched on here, inside a broker that is about to be thrown away.
inside event-bus rabbitmq-plugins enable rabbitmq_management >/dev/null
broker() {
  inside event-bus wget -qO- --header "Authorization: Basic $(printf 'check:made-up-for-this-check' | base64)" \
    --header 'Content-Type: application/json' --post-data "$2" "http://127.0.0.1:15672/api/$1"
}
broker exchanges/%2F/cka.events/publish '{"routing_key":"cka.event.ContentSummarised","payload_encoding":"string",
  "properties":{"content_type":"application/json","headers":{"__TypeId__":"ContentSummarised"}},
  "payload":"{\"chainId\":\"11111111-2222-3333-4444-555555555555\",\"content\":{\"sourceUri\":\"https://example.test/check\",\"title\":\"Production check\",\"contentType\":\"Sprint Refinement\",\"transcript\":\"Said.\",\"platformSummary\":\"Summed.\"},\"summary\":{\"text\":\"Written before the containers were replaced.\",\"producedBy\":{\"provider\":\"check\",\"model\":\"none\"},\"promptVersion\":1}}"}' >/dev/null

# Read by whoever runs this, not by the containers' account: on CI those are different people.
note_readable() { grep -q 'Written before the containers were replaced' "$WORK/data/vault/Production check.md" 2>/dev/null; }
wait_for 30 note_readable \
  && pass "a note is readable on the host by user $(id -u)" \
  || fail "no readable note on the host: $(ls -la "$WORK/data/vault")"

# The moment the database was created. A new database would have a later one.
created() { [ -e "$WORK/data/db/cka.db" ] && python3 -Ic 'import sqlite3, sys; print(sqlite3.connect(f"file:{sys.argv[1]}?mode=ro", uri=True).execute("select max(installed_on) from flyway_schema_history").fetchone()[0])' "$WORK/data/db/cka.db" || true; }
# An event nobody has read yet.
inside event-bus rabbitmqctl -q eval 'rabbit_amqqueue:declare(rabbit_misc:r(<<"/">>, queue, <<"waiting">>), true, false, [], none, <<"check">>).' >/dev/null
broker exchanges/%2F/amq.default/publish '{"routing_key":"waiting","payload":"x","payload_encoding":"string","properties":{"delivery_mode":2}}' >/dev/null
waiting() { inside event-bus rabbitmqctl -q list_queues name messages | grep "^waiting.1$" || true; }

database=$(created)
event=$(waiting)
certificate=$(ca || true)
echo "Replacing every container…"
compose down >/dev/null 2>&1
start
note_readable && pass "the note is still there" || fail "the note is gone"
kept() { [ -n "$2" ] && [ "$2" = "$3" ] && pass "$1" || fail "not $1: before '$2', after '$3'"; }
kept "the database is the same one" "$database" "$(created)"
kept "the event nobody had read is still waiting" "$event" "$(waiting)"
kept "Caddy kept its certificates" "$certificate" "$(ca || true)"

echo
[ "$FAILURES" -eq 0 ] && { echo "Production images verified."; exit 0; }
echo "$FAILURES checks failed."
exit 1
