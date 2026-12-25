#!/usr/bin/env bash
# T26 — a person can sign in and out from the front end, in a real browser.
#
# What only this can see: whether a browser on the front end's port will send the backend's session
# cookie and forged-request token across origins, and read the answer. The Java tests use a client
# that enforces none of those rules, which is how the CORS bug in #24 went unnoticed.
#
# Needs Node 22 or later on the host, whose built-in WebSocket t26_sign_in.mjs uses.
#
# New to bash? lib.sh's header comment explains the recurring idioms used here.
set -euo pipefail
cd "$(dirname "$0")/../.."   # app/
source scripts/tests/lib.sh
FAILURES=0

BROWSER=$(find_browser) || { fail "no Chrome/Chromium found — this criterion cannot be checked without one"; exit 1; }

PROFILE=$(mktemp -d)
# Port 0 asks Chrome to choose a free one, which it writes to this file in its profile directory.
"$BROWSER" --headless --disable-gpu --no-sandbox --disable-dev-shm-usage --no-first-run \
           --user-data-dir="$PROFILE" --remote-debugging-port=0 about:blank >"$PROFILE/output" 2>&1 &
CHROME=$!
disown   # or bash reports the kill below as though something had gone wrong
trap 'pkill -9 -f "$PROFILE" 2>/dev/null || true; rm -rf "$PROFILE" 2>/dev/null || true' EXIT
chrome_ready() { [ -s "$PROFILE/DevToolsActivePort" ]; }
# Chrome's first start on a CI runner has taken 18 seconds, and once it was not done in 30.
wait_for 90 chrome_ready || {
  fail "Chrome never opened its DevTools port"
  if kill -0 "$CHROME" 2>/dev/null; then echo "  it is still running, and said:"; else echo "  it has stopped, and said:"; fi
  tail -20 "$PROFILE/output" | sed 's/^/    /'
  exit 1
}

# The script prints a sentence for each step it completes, then stops at the first that fails.
if OUTPUT=$(printf '%s' "$CKA_LOCAL_PASSWORD" | node scripts/tests/t26_sign_in.mjs \
              "$(head -1 "$PROFILE/DevToolsActivePort")" "http://localhost:${FRONTEND_PORT:-3000}"); then
  while read -r sentence; do pass "$sentence"; done <<<"$OUTPUT"
else
  fail "signing in from the front end: $OUTPUT"
fi

exit $(( FAILURES > 0 ))
