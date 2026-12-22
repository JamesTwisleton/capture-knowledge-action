#!/usr/bin/env bash
# T01 AC1 — the environment comes up and answers, including to a real browser —
# and answers this machine only, with no credentials given to the front end.
# New to bash? lib.sh's header comment explains the recurring idioms used here
# (set -euo pipefail, $(...), the "condition && pass || fail" pattern, and so on).
set -euo pipefail
cd "$(dirname "$0")/../.."   # app/
# dirname "$0" is the directory this script itself lives in (scripts/tests); ../..
# from there is app/, where docker-compose.yml and everything below expects to run.
source scripts/tests/lib.sh
FAILURES=0

# Loop over the three service names, one at a time, running the same check on each.
for svc in event-bus backend frontend; do
  healthy "$svc" \
    && pass "$svc is healthy" \
    || fail "$svc never became healthy — does its healthcheck command exist in the image?"
done

# Retried, not one-shot: this runs alongside t01_hot_reload_backend.test.sh and
# t03_hot_reload_frontend.test.sh, which are busy recompiling and restarting these same
# two services. Both are already confirmed "healthy" above, so a single request landing
# mid-restart is a transient blip to ride out, not a real failure.
#
# Each check below follows the same shape: define a small function, then hand its name
# to wait_for, which calls it repeatedly (see lib.sh) until it succeeds or times out.
# curl flags used throughout: -f fails (non-zero exit) on an HTTP error status rather
# than printing the error page as if it were a success; -s is silent (no progress
# meter); -S shows the actual error even with -s; -m N caps the request at N seconds;
# -o /dev/null discards the response body when only the status/headers matter.
backend_up() { curl -fsS -m 5 "http://localhost:${BACKEND_PORT}/actuator/health" | grep -q '"status":"UP"'; }
# grep -q: exit successfully the instant a match is found, print nothing either way —
# here it's only ever used for its exit code, never its output.
wait_for 30 backend_up \
  && pass "backend serves /actuator/health (Actuator, as T02 requires)" \
  || fail "backend /actuator/health did not report UP"

frontend_up() { curl -fsS -m 5 -o /dev/null "http://localhost:${FRONTEND_PORT}"; }
wait_for 30 frontend_up \
  && pass "frontend serves a page" \
  || fail "frontend did not respond"

# Regression test: the page used to say "Unreachable" forever, because Actuator sent no
# Access-Control-Allow-Origin and curl — unlike a browser — doesn't enforce CORS, so
# nothing here caught it. Only checking the header itself proves what fetch() sees.
cors_header_present() {
  # -D - dumps the response headers to stdout ("-" means "the terminal", not a file);
  # -o /dev/null throws the body away since only a header is being checked here;
  # -H adds a custom request header, mimicking the Origin header a real browser sends.
  curl -fsS -m 5 -D - -o /dev/null -H "Origin: http://localhost:${FRONTEND_PORT}" \
       "http://localhost:${BACKEND_PORT}/actuator/health" \
    | grep -qi "^access-control-allow-origin: http://localhost:${FRONTEND_PORT}"
    # grep -i: case-insensitive, since HTTP header names aren't guaranteed a specific
    # case. The leading ^ anchors the match to the start of a line, so this matches
    # the header line itself rather than the header's value appearing anywhere else.
}
wait_for 30 cors_header_present \
  && pass "backend answers the frontend's origin with Access-Control-Allow-Origin" \
  || fail "no CORS header for the frontend's origin — a real browser will report this as unreachable"

# What Docker bound, read from every running container in the project, so a port or a service
# added later is covered without an edit here. One line per binding:
# "/name 127.0.0.1:8080->8080/tcp". Host networking publishes nothing yet exposes everything the
# container listens on, so it gets a line of its own, which fails.
bindings=$(docker compose ps -q | xargs docker inspect -f \
  '{{if eq .HostConfig.NetworkMode "host"}}{{.Name}} host network{{println}}{{end}}{{range $port, $binds := .NetworkSettings.Ports}}{{range $binds}}{{$.Name}} {{.HostIp}}:{{.HostPort}}->{{$port}}{{println}}{{end}}{{end}}' \
  | sed '/^$/d')
exposed=$(grep -v ' 127\.0\.0\.1:' <<<"$bindings" || true)
# The first test is there because an empty list would otherwise pass.
[ -n "$bindings" ] && [ -z "$exposed" ] \
  && pass "every published port is bound to 127.0.0.1:"$'\n'"$bindings" \
  || fail "ports not bound to 127.0.0.1 (none listed means none found):"$'\n'"$exposed"

# Names only: the template drops everything after "=" before Docker prints it. An allowlist, not
# a search for secret-looking names, so a credential passed under a new name fails too. The
# first five come from the image, the last two from docker-compose.yml.
names=$(docker inspect -f '{{range .Config.Env}}{{index (split . "=") 0}}{{println}}{{end}}' \
  "$(docker compose ps -q frontend)" | sed '/^$/d')
unexpected=$(grep -vxE 'PATH|NODE_VERSION|YARN_VERSION|PORT|HOSTNAME|NEXT_PUBLIC_API_URL|WATCHPACK_POLLING' <<<"$names" || true)
[ -z "$unexpected" ] \
  && pass "the front end container has no variables beyond the ones it needs" \
  || fail "unexpected variables in the front end container:"$'\n'"$unexpected"

exit $(( FAILURES > 0 ))
