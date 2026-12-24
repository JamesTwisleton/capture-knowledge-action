#!/usr/bin/env bash
# Runs T09's one-time Google consent flow and stores the refresh token in data/secrets, without showing
# it. Needs Docker and a browser on this computer. ./setup.sh calls this, once it has the client's ID
# and secret.
#
# Once, per machine, per Google account. A refresh token is what lets CKA keep reading the
# recordings folder with nobody present; access tokens last an hour and are renewed from it silently.
set -euo pipefail
cd "$(dirname "$0")/.."   # app/

[ -f .env ] || { echo "Run ./app/setup.sh first."; exit 1; }

# Google sends the browser back to this port. Any will do: a Desktop-app OAuth client accepts every
# loopback port. Docker stops with an error if this one is taken; run the script again.
port=$((49152 + RANDOM % 16384))

echo "Starting…"
# Built separately, because building during `run` can write to standard output too.
docker compose build -q backend
# A container of its own beside the stack, whether or not that is running. `run` publishes only
# this port, on this computer only, and none of the service's own. -T keeps the token, which is all
# that reaches standard output, apart from the messages; Maven's output is sent to join those.
# </dev/null because it would otherwise swallow answers being piped into a script that calls this.
token=$(docker compose run --rm --no-deps -T --publish "127.0.0.1:$port:$port" backend bash -c '
  mvn -q compile dependency:build-classpath -Dmdep.outputFile=/tmp/classpath >&2 &&
  exec java -cp "target/classes:$(cat /tmp/classpath)" com.cka.provider.capture.GoogleConsent "$0"' "$port" </dev/null)

[[ $token =~ ^[A-Za-z0-9/._~+-]+$ ]] || { echo "What came back is not a refresh token. Nothing has changed."; exit 1; }

# A new file that then replaces the old one, so stopping half-way leaves the old one. umask makes it 0600.
umask 077
trap 'rm -f data/.new-token' EXIT
printf %s "$token" >data/.new-token
mv -f data/.new-token data/secrets/cka.capture.google-drive.refresh-token
echo "CKA is connected to Google Drive."
