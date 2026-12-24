#!/usr/bin/env bash
# T20 — google-consent.sh works with Docker alone. GoogleConsentTest proves the exchange with
# Google; this proves what it cannot see: that the browser on this computer reaches a flow running
# in a container, that nothing else can, and that the token lands in .env and not on the screen.
# New to bash? lib.sh's header comment explains the recurring idioms used here.
set -euo pipefail
cd "$(dirname "$0")/../.."   # app/
source scripts/tests/lib.sh
FAILURES=0
tmp=$(mktemp -d)
port=
# Killing the script does not stop its container, so once its port is known an early exit removes that too.
cleanup() {
  kill "${consent:-}" 2>/dev/null || true
  [ -z "$port" ] || docker ps -q --filter "publish=$port" | xargs docker rm -f >/dev/null 2>&1 || true
  rm -rf "$tmp"
}
trap cleanup EXIT

# --- A real container, stopped just short of Google by declining.
# An invented OAuth client, laid over .env's so no real one is used.
cat >"$tmp/client.yml" <<'YML'
services:
  backend:
    environment:
      - GOOGLE_CLIENT_ID=test-client
      - GOOGLE_CLIENT_SECRET=test-secret
YML
before=$(cksum <.env)
# Added to any files already chosen: CI has one that gives the image build its cached downloads.
COMPOSE_FILE="${COMPOSE_FILE:-docker-compose.yml}:$tmp/client.yml" scripts/google-consent.sh >"$tmp/out" 2>&1 &
consent=$!

link_shown() { grep -q '^https://accounts.google.com' "$tmp/out"; }
wait_for 180 link_shown || { fail "no link to approve was shown:"; cat "$tmp/out"; exit 1; }
link=$(grep '^https://accounts.google.com' "$tmp/out")
port=$(sed -E 's/.*redirect_uri=http:\/\/127\.0\.0\.1:([0-9]+).*/\1/' <<<"$link")
state=$(sed -E 's/.*[?&]state=([^&]+).*/\1/' <<<"$link")

published=$(docker inspect -f '{{range .NetworkSettings.Ports}}{{range .}}{{.HostIp}}:{{.HostPort}}{{println}}{{end}}{{end}}' \
  "$(docker ps -q --filter "publish=$port")" | sed '/^$/d')
[ "$published" = "127.0.0.1:$port" ] \
  && pass "the consent container publishes its one port, on 127.0.0.1" \
  || fail "the consent container publishes: $published"

answer() { curl -s -m 5 -o /dev/null -w '%{http_code}' "http://127.0.0.1:$port/oauth2callback?error=access_denied&state=$1"; }
[ "$(answer guessed)" = 400 ] \
  && pass "an answer with the wrong state is refused" || fail "an answer with the wrong state was not refused"
[ "$(answer "$state")" = 200 ] \
  && pass "the browser's answer reaches the container" || fail "the browser's answer did not reach the container"
wait "$consent" && fail "declining was reported as success" || pass "declining ends the script with an error"
[ "$(cksum <.env)" = "$before" ] && pass "declining leaves .env alone" || fail "declining changed .env"

# --- What the script does with the token, on a copy, with a `docker` whose container answers $reply.
# Like the real one, it builds during `run` if nothing has yet, printing as it goes, and `run` reads
# any input it is given.
mkdir -p "$tmp/app/scripts" "$tmp/bin"
cp scripts/google-consent.sh "$tmp/app/scripts/"
cat >"$tmp/bin/docker" <<'SH'
#!/bin/sh
case "$2" in
  build) touch "$0.built" ;;
  run) cat >/dev/null; [ -f "$0.built" ] || echo "#1 building"; printf '%s\n' "$reply" ;;
esac
SH
chmod +x "$tmp/bin/docker"
save() { reply=$1 PATH="$tmp/bin:$PATH" "$tmp/app/scripts/google-consent.sh" 2>&1; }

# Awkward on purpose: a byte that is not UTF-8, a value the shell would expand, and the token's line
# written twice, once as Compose also accepts it.
env_with() { printf '%s\n' $'# caf\xe9' "LLM_API_KEY='a \$b \\c'" "GOOGLE_REFRESH_TOKEN=$1" "$2" 'LAST=1'; }
env_with old ' export GOOGLE_REFRESH_TOKEN : old' >"$tmp/app/.env"
env_with "'1//new-token_1'" "GOOGLE_REFRESH_TOKEN='1//new-token_1'" >"$tmp/expected"
shown=$(echo "an answer for the caller" | { save '1//new-token_1'; cat >"$tmp/left"; }) || true
cmp -s "$tmp/app/.env" "$tmp/expected" \
  && pass "the token replaces the old one in .env and nothing else changes" || fail ".env is not as expected"
[[ $(ls -l "$tmp/app/.env") == -rw-------* ]] \
  && pass ".env is readable by its owner only" || fail ".env is readable by other accounts"
[ -s "$tmp/left" ] \
  && pass "input meant for the calling script is left to it" || fail "input meant for the calling script was swallowed"
grep -q new-token <<<"$shown" && fail "the token was shown" || pass "the token is not shown"

save 'not a token' >/dev/null && fail "an answer that is not a token was accepted" || true
cmp -s "$tmp/app/.env" "$tmp/expected" \
  && pass "an answer that is not a token leaves .env alone" || fail "an answer that is not a token was written to .env"

# No line for the token, no newline at the end, and .env a link to the real file.
printf 'LAST=1' >"$tmp/shared"
ln -sf ../shared "$tmp/app/.env"
save '1//new-token_1' >/dev/null || true
[ "$(cat "$tmp/shared")" = "GOOGLE_REFRESH_TOKEN='1//new-token_1'"$'\n''LAST=1' ] \
  && pass "a missing line is added, through a linked .env" || fail "a missing line was not added, or the link was replaced"

exit $(( FAILURES > 0 ))
