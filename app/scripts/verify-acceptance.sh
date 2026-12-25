#!/usr/bin/env bash
# Proves the acceptance criteria for T01–T10, T14, T20, T24 and T26 against a real running stack.
# CI runs this on every push; so can you:
#
#     ./app/scripts/verify-acceptance.sh        KEEP_UP=1 to leave the stack running
#                                               (store a password first, to sign in to it)
#
# Each criterion is its own file under scripts/tests/, named to match — find out why
# one failed by opening one short file, not searching one long one. Once the stack is
# healthy most of them don't depend on each other, so they run in phases (read-only
# checks together, then the two that force a recompile — see run_phase below for why
# those are split — then the rest one at a time): the checks were never
# what made this slow, the cold Docker build and Maven resolve were.
#
# New to bash? scripts/tests/lib.sh's header comment explains the idioms shared with
# the test files this script calls; below are the ones specific to this file.
set -euo pipefail
cd "$(dirname "$0")/.."   # app/, where docker-compose.yml lives
source scripts/tests/lib.sh

# "${VAR:-default}" means "use $VAR if it's set and non-empty, otherwise use default"
# — this is what lets you override a port by setting the environment variable
# yourself before running this script, while still working with no setup at all.
# `export` makes each of these visible not just to this script but to every process
# it launches afterwards — including each test file, which is a separate script run
# as its own process and so wouldn't otherwise see these values.
export BACKEND_PORT="${BACKEND_PORT:-8080}"
export FRONTEND_PORT="${FRONTEND_PORT:-3000}"
export JVM_DEBUG_PORT="${JVM_DEBUG_PORT:-5005}"
SERVICES="event-bus backend frontend"

cleanup() {
  [ "${KEEP_UP:-0}" = "1" ] && return 0
  echo "Tearing down…"
  docker compose down -v >/dev/null 2>&1 || true
}
# Same idea as the trap in t03_hot_reload_frontend.test.sh: run cleanup() automatically
# whenever this script exits, for any reason, rather than only on the "everything
# went fine" path — otherwise a failed or interrupted run would leave containers
# running behind it.
trap cleanup EXIT

all_healthy() { for s in $SERVICES; do healthy "$s" || return 1; done; }

# Compose needs a .env; it is gitignored, so CI starts from the committed template.
[ -f .env ] || cp .env.example .env

env_value() { sed -n "s/^$1=//p" .env | tail -1; }
case "$(env_value SPRING_PROFILES_ACTIVE)" in
  *production*) echo "These checks sign in as the local account, which the production profile in .env refuses."; exit 1 ;;
esac
case "$(env_value CKA_DEMO_MODE)" in
  *[Tt][Rr][Uu][Ee]*) echo "These checks look for CKA's files in data/db and data/vault, which demo mode in .env does not use."; exit 1 ;;
esac
# The local account's password, looked for where the backend does and in the same order: its secret
# file, then the environment, then .env. With none, one is made up for this run, which Compose passes on.
password_file=data/secrets/cka.access.local-password
if [ -f $password_file ]; then
  CKA_LOCAL_PASSWORD=$(cat $password_file 2>/dev/null) && [ -n "$CKA_LOCAL_PASSWORD" ] \
    || { echo "$password_file is empty, or you may not read it, so these checks cannot sign in."; exit 1; }
fi
CKA_LOCAL_PASSWORD="${CKA_LOCAL_PASSWORD:-$(env_value CKA_LOCAL_PASSWORD)}"
export CKA_LOCAL_PASSWORD="${CKA_LOCAL_PASSWORD:-$(openssl rand -hex 16)}"

# Both containers run as UID 1000, matching a real developer's usual host UID — but CI
# checks the repo out as the runner's own account, which isn't UID 1000 and leaves the
# tree group/other read-only. Docker Desktop's mount layer doesn't enforce that, which
# is why this never surfaces locally; a native Linux bind mount does. Without this the
# backend can't create target/ and the frontend can't write next-env.d.ts.
#
# `chmod -R o+rwX backend frontend` recursively (-R) adds ("+") read and write for
# "other" (o — anyone who isn't the owner or group, which is exactly the mismatched-UID
# case above) to everything under both directories. The capital X, as opposed to a
# lowercase x, adds the executable bit only to things that already have it for someone
# (i.e. directories, so they stay traversable) — it deliberately does NOT make every
# plain file spuriously executable the way a plain `+x` would.
#
# data/ gets the same treatment, and has to be created first. It is gitignored, so a fresh
# checkout has neither the vault nor the database directory; left alone, Docker creates the
# bind-mount source itself at `up` time and owns it as root, which the UID-1000 container then
# cannot write to. The backend dies during Flyway's migration with SQLITE_CANTOPEN, never
# becomes healthy, and every check after it fails naming something other than the real cause.
mkdir -p data/db data/vault data/demo data/transcripts
chmod -R o+rwX backend frontend data/db data/vault data/demo data/transcripts # not data/secrets

echo "Building and starting the stack…"
# Try up to three times: 1, then 2, then 3.
for attempt in 1 2 3; do
  docker compose up -d --build >/dev/null && break
  # `break` exits the loop immediately once a build succeeds — the retries below only
  # happen when the line above actually failed.
  [ "$attempt" = 3 ] && { echo "compose up failed three times — giving up"; exit 1; }
  # Docker Hub resets connections on CI runners often enough to be worth retrying.
  echo "  registry hiccup, retrying…"
  sleep $(( attempt * 15 ))
done

# A harness that fails without saying why is half a harness — dump the evidence.
diagnose() {
  for s in $SERVICES; do
    healthy "$s" && continue
    # `continue` skips straight to the next loop iteration — this service is fine, so
    # there's nothing to diagnose about it.
    local id; id=$(docker compose ps -q "$s" 2>/dev/null)
    echo
    echo "--- $s did not become healthy ---"
    # docker inspect -f '{{ ... }}' again (see lib.sh's healthy() for the basics of
    # this Go-template syntax). Reading these two left to right:
    #   {{.State.Status}}                     → e.g. "running" or "exited"
    #   {{.State.ExitCode}}                   → the process's exit code
    #   {{if .State.Health}}...{{else}}...{{end}}
    #                                          → print one thing if a healthcheck
    #                                            exists, another if it doesn't
    [ -n "$id" ] && docker inspect -f '  state={{.State.Status}} exit={{.State.ExitCode}} health={{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$id" 2>/dev/null
    # {{range .State.Health.Log}}...{{end}} loops over every recorded healthcheck
    # probe and prints each one's output — the same "for x in list" idea Go templates
    # borrow from, just with different syntax than bash's own for-loops above.
    [ -n "$id" ] && docker inspect -f '{{if .State.Health}}  last probe: {{range .State.Health.Log}}{{.Output}}{{end}}{{end}}' "$id" 2>/dev/null | head -5
    # `sed 's/^/  /'` inserts two spaces at the start (^) of every line it's given —
    # simple indentation, so this container's logs read as nested under its heading
    # rather than blending into the rest of the script's own output.
    docker compose logs --tail=40 --no-color "$s" 2>&1 | sed 's/^/  /'
  done
  echo
}

# CI runners start cold: no image layer cache, no warm Maven repository. Be generous.
echo "Waiting for healthchecks…"
wait_for 600 all_healthy || { echo "  not everything went healthy"; diagnose; }

FAILURES=0

# Runs the given test files in parallel and folds their results into $FAILURES.
#
# This is the one genuinely bash-specific trick in this folder: launching several
# programs at once and then waiting for all of them, rather than running them one
# after another. The pieces:
#   - `names=() files=() pids=()` declares three empty arrays — ordered lists, each
#     growing in step with the others so that index 0 in every array describes the
#     same test file, index 1 describes the next, and so on.
#   - Ending a command with `&` instead of running it normally starts it "in the
#     background": bash immediately moves on to the next line rather than waiting for
#     that command to finish.
#   - `$!` immediately after a backgrounded command is that command's process ID
#     (PID) — the only way to refer back to it later, since it's now running
#     independently of this script.
#   - `names+=("$name")` appends one element onto the end of an array.
run_phase() {
  local names=() files=() pids=()
  local t name out
  for t in "$@"; do
    name=$(basename "$t" .test.sh)
    # basename strips the directory part of a path, leaving just the filename;
    # giving it a second argument also strips that exact suffix if the filename ends
    # with it — so "scripts/tests/hygiene.test.sh" becomes plain "hygiene".
    out=$(mktemp)
    "$t" >"$out" 2>&1 &
    # Run this one test file, sending both its normal and error output into its own
    # temp file rather than straight to the terminal — with several of these running
    # at once, letting them all print directly would interleave into an unreadable
    # mess. Each one's output gets printed in full, in order, once it's finished.
    names+=("$name"); files+=("$out"); pids+=("$!")
  done
  local i
  # "${!pids[@]}" — the ! here means "the INDICES of this array", i.e. 0, 1, 2, ...,
  # not the process IDs themselves. Looping over indices, rather than over the PIDs
  # directly, is what lets this line up each PID with the matching name and output
  # file stored at that same position in the other two arrays.
  for i in "${!pids[@]}"; do
    wait "${pids[$i]}" || FAILURES=$((FAILURES + 1))
    # `wait PID` blocks until that specific background process finishes, and then
    # yields ITS exit code as if `wait` itself were that command — so this reports a
    # failure for each test file that failed, without caring what order they actually
    # finished in.
    echo
    echo "${names[$i]}"
    cat "${files[$i]}"
  done
  rm -f "${files[@]}"
  # "${files[@]}" expands to every element of the array, each still separately
  # quoted — the same "$@" idea mentioned in lib.sh, applied to an array instead of a
  # function's arguments.
}

echo
echo "Running acceptance checks…"

# Phase 1: safe to run together against the stack, because nothing here contends with anything
# else here. Read-only, with one exception: t06_knowledge_vault publishes one event and removes
# the note it produces, and no other check looks at the vault.
run_phase scripts/tests/t01_environment.test.sh scripts/tests/t01_debugger.test.sh \
          scripts/tests/t01_documentation.test.sh scripts/tests/hygiene.test.sh \
          scripts/tests/t06_knowledge_vault.test.sh scripts/tests/t07_event_bus.test.sh \
          scripts/tests/t10_sql_persistence.test.sh \
          scripts/tests/t14_audit_chain.test.sh

# Phase 2: each of these forces a real recompile (Maven, Turbopack). Running them
# alongside phase 1's HTTP probes is what made t01_environment see sustained 500s on
# CI's weaker CPU — genuine contention, not flakiness to hide behind a longer timeout.
# They don't touch each other's files or services, so they still run together.
run_phase scripts/tests/t01_hot_reload_backend.test.sh scripts/tests/t03_hot_reload_frontend.test.sh

# On its own because it compiles into the same target/ as phase 2's backend check.
run_phase scripts/tests/t20_google_consent.test.sh

# Phase 3: one at a time. t04 stops the backend container to
# prove the page goes red, which would fail every other check in the suite if it ran
# alongside them. It restores the backend on its way out, including on failure, so a
# KEEP_UP=1 run still leaves a working stack behind.
#
# t26 goes just before it, on its own: it drives a browser, and Chrome beside phase 2's compilers
# is the contention that phase exists to avoid.
run_phase scripts/tests/t26_sign_in.test.sh
run_phase scripts/tests/t04_connectivity.test.sh

# After t04, because it restarts the broker.
run_phase scripts/tests/t26_broker_password.test.sh

# Last, because it restarts the backend.
run_phase scripts/tests/t20_setup_and_start.test.sh

echo
[ "$FAILURES" -eq 0 ] && { echo "All acceptance criteria verified."; exit 0; }
echo "$FAILURES check file(s) failed."
exit 1
