#!/usr/bin/env bash
# T26 — nobody can use RabbitMQ's default password, on a new installation or an old one, and the
# password CKA makes instead stays out of sight.
#
# No JUnit test can see this: it is what start-broker.sh does to the real broker's stored users,
# and what Docker shows about the containers.
#
# New to bash? lib.sh's header comment explains the recurring idioms used here.
set -euo pipefail
cd "$(dirname "$0")/../.."   # app/
source scripts/tests/lib.sh
FAILURES=0

# The status RabbitMQ gives guest:guest: 401 means refused.
as_guest() {
  docker compose exec -T backend curl -s -m 5 -o /dev/null -w '%{http_code}' -u guest:guest \
    http://event-bus:15672/api/overview </dev/null || true
}
broker() { docker compose exec -T event-bus "$@" </dev/null; }

backend_signed_in() { broker_api /connections 2>/dev/null | grep '"user":"cka"' >/dev/null; }
wait_for 60 backend_signed_in \
  && pass "the backend signs in with the password the broker made" \
  || fail "the backend is not signed in to the broker as cka"
[ "$(as_guest)" = 401 ] \
  && pass "the default password is refused" \
  || fail "RabbitMQ answers guest:guest with $(as_guest), not 401"

password=$(broker cat /run/broker/spring.rabbitmq.password)
[ "${#password}" -ge 30 ] || fail "the broker's password has only ${#password} characters"
shown=""
look() { # a command whose output must not contain the password, which grep must not get as an argument
  local output; output=$("$@" 2>&1) || fail "could not look in: $1 $2 $3"
  ! grep -F -f <(printf '%s' "$password") >/dev/null <<<"$output" || shown="$shown, $1 $2 $3"
}
look docker inspect $(docker compose ps -aq)
look docker compose logs
look docker compose top
[ -z "$shown" ] \
  && pass "the password is not in docker inspect, the logs or the process list" \
  || fail "the password appears in:${shown#,}"

# This file alone, because somebody may have published it for themselves in an override.
configured=$(docker compose -f docker-compose.yml config)
! grep 'target: 15672' >/dev/null <<<"$configured" \
  && pass "RabbitMQ's management page is not published" \
  || fail "RabbitMQ's management page is published"

# The folder people put their keys in. The broker's own folder, above, shows that Spring reads it.
name="acceptance-check-$$"
echo made-up >"data/secrets/$name"
docker compose exec -T backend cat "/run/secrets/cka/$name" </dev/null >/dev/null 2>&1 \
  && pass "a file in app/data/secrets reaches the backend" \
  || fail "the backend cannot read app/data/secrets"
rm -f "data/secrets/$name"

# An older installation: guest has its default password, and cka is not what the file says.
broker rabbitmqctl -q add_user guest guest >/dev/null 2>&1 || broker rabbitmqctl -q change_password guest guest
broker rabbitmqctl -q set_user_tags guest administrator
broker rabbitmqctl -q change_password cka something-else
echo "  restarting the broker…"
docker compose restart event-bus >/dev/null 2>&1
wait_for 120 backend_signed_in \
  && pass "after an upgrade, the backend signs in" \
  || fail "after an upgrade, the backend cannot sign in"
broker rabbitmqctl -q authenticate_user guest guest >/dev/null 2>&1 && [ "$(as_guest)" = 401 ] \
  && pass "after an upgrade, the default password is refused even though it is right" \
  || fail "after an upgrade, RabbitMQ answers guest:guest with $(as_guest), not 401"
broker rabbitmqctl -q delete_user guest

exit $(( FAILURES > 0 ))
