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
trap 'kill "${consent:-}" 2>/dev/null || true; rm -rf "$tmp"' EXIT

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
COMPOSE_FILE="docker-compose.yml:$tmp/client.yml" scripts/google-consent.sh >"$tmp/out" 2>&1 &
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

# --- What the script does with the token, on a copy, with `docker` replaced by whatever $reply is.
mkdir -p "$tmp/app/scripts" "$tmp/bin"
cp scripts/google-consent.sh "$tmp/app/scripts/"
printf '#!/bin/sh\nprintf "%%s\\n" "$reply"\n' >"$tmp/bin/docker"
chmod +x "$tmp/bin/docker"
save() { reply=$1 PATH="$tmp/bin:$PATH" "$tmp/app/scripts/google-consent.sh" 2>&1; }

printf '%s\n' '# a comment' "LLM_API_KEY='a \$b \\c'" 'GOOGLE_REFRESH_TOKEN=old' 'LAST=1' >"$tmp/app/.env"
sed "s|=old|='1//new-token_1'|" "$tmp/app/.env" >"$tmp/expected"
shown=$(save '1//new-token_1') || true
cmp -s "$tmp/app/.env" "$tmp/expected" \
  && pass "the token replaces the old one in .env and nothing else changes" || fail ".env is not as expected"
[[ $(ls -l "$tmp/app/.env") == -rw-------* ]] \
  && pass ".env is readable by its owner only" || fail ".env is readable by other accounts"
grep -q new-token <<<"$shown" && fail "the token was shown" || pass "the token is not shown"

save $'1//x\nCKA_PROVIDER_LLM=anthropic' >/dev/null && fail "an answer that is not a token was accepted" || true
cmp -s "$tmp/app/.env" "$tmp/expected" \
  && pass "an answer that is not a token leaves .env alone" || fail "an answer that is not a token was written to .env"

exit $(( FAILURES > 0 ))
