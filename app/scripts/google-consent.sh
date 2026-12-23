#!/usr/bin/env bash
# Runs T09's one-time Google consent flow and puts the refresh token in app/.env, without showing
# it. Needs Docker and a browser on this computer. T20's ./setup.sh will call this.
#
# Once, per machine, per Google account. A refresh token is what lets CKA keep reading the
# recordings folder with nobody present; access tokens last an hour and are renewed from it silently.
set -euo pipefail
cd "$(dirname "$0")/.."   # app/

[ -f .env ] || { echo "No app/.env — copy .env.example to .env and fill in the Google client id and secret."; exit 1; }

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

# Anything else would be written into .env as settings.
[[ $token =~ ^[A-Za-z0-9/._~+-]+$ ]] || { echo "What came back is not a refresh token. app/.env is unchanged."; exit 1; }

# The line is replaced where it stands, in a copy that is then moved over .env, so stopping half-way
# leaves the old file. umask makes the copy 0600. sed reads its instruction from <(…) because a command
# line, unlike that, is visible to every account in `ps`.
umask 077
export LC_ALL=C        # so that sed accepts any bytes in the rest of the file
# Every way of writing the line that Compose accepts: the last one wins, so none may be left behind.
line='^[[:space:]]*(export[[:space:]]+)?GOOGLE_REFRESH_TOKEN[[:space:]]*='
env=$(realpath .env)   # the file itself, where .env is a link
new=$env.consent.local
rm -f "$new"
trap 'rm -f "$new"' EXIT
{ grep -Eq "$line" "$env" || echo 'GOOGLE_REFRESH_TOKEN='; cat "$env"; } \
  | sed -E -f <(echo "s#$line.*#GOOGLE_REFRESH_TOKEN='$token'#") >"$new"
mv -f "$new" "$env"
echo "CKA is connected to Google Drive. The token is in app/.env."
