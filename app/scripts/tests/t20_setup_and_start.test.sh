#!/usr/bin/env bash
# T20 — setup.sh stores what a person types, and start.sh starts CKA with it. No JUnit test can see
# either: what Compose reads back, who may read the files, what the terminal shows.
#
# Every key here is made up, and setup.sh runs only on a copy in a temporary folder. It never touches
# this checkout's .env or data. New to bash? lib.sh's header comment explains the idioms.
set -euo pipefail
cd "$(dirname "$0")/../.."   # app/
source scripts/tests/lib.sh
FAILURES=0
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

check() { if "${@:2}"; then pass "$1"; else fail "$1"; fi; }   # check "what is true" command...
not() { ! "$@"; }

# A fresh clone in $app, and a stand-in for the consent script, which has a test of its own.
fresh() {
  app=$(mktemp -d "$tmp/XXXXXX") secrets=$app/data/secrets
  mkdir -p "$app/scripts" "$secrets"
  cp setup.sh start.sh .env.example docker-compose.yml "$app/"
  cat >"$app/scripts/google-consent.sh" <<'SH'
#!/bin/sh
[ -d data/db ] && [ -d data/vault ] && [ -d data/demo ] || exit 1   # or Docker makes them, on Linux as root
echo asked >>consent-log
printf 1//made-up-token >data/secrets/cka.capture.google-drive.refresh-token
SH
  chmod +x "$app/scripts/google-consent.sh"
}
# One argument per question.
answer() {
  printf '%s\n' "$@" | (cd "$app" && ./setup.sh) >"$app/shown" 2>&1 || { fail "setup.sh stopped:"; tail -3 "$app/shown"; }
}
secret_is() { [ "$(cat "$secrets/$1" 2>/dev/null)" = "$2" ]; }
# A value as the backend's container would get it. Compose doubles each $ when it prints.
compose_reads() {
  [ "$(cd "$app" && env -u COMPOSE_FILE docker compose config --format json \
       | node -p 'JSON.parse(fs.readFileSync(0)).services.backend.environment["'"$1"'"].replaceAll("$$", "$")')" = "$2" ]
}
bash_reads() { [ "$(set +u; . "$app/.env"; echo "${!1}")" = "$2" ]; }
unchanged() { [ "$(cd "$app" && cat .env data/secrets/* | cksum)" = "$before" ]; }
remember() { before=$(cd "$app" && cat .env data/secrets/* | cksum); }

# --- A first run that answers everything. The phrase has what Compose or Bash might change.
fresh
phrase='duck & $HOME # "é" 100%'
# Every program setup.sh starts is logged with its arguments, which are what `ps` shows. It has no others.
mkdir "$tmp/bin"
for program in cat chmod cp dirname docker grep id mkdir mv od realpath rm sed stty tail tr uname; do
  printf '#!/bin/sh\necho "$0 $*" >>"%s/arguments"\nPATH="%s" exec "%s" "$@"\n' "$tmp" "$PATH" "$(command -v $program)" >"$tmp/bin/$program"
done
chmod +x "$tmp/bin"/*
ln -s "$(command -v bash)" "$tmp/bin/bash"
PATH=$tmp/bin answer made-up-anthropic yes made-up-jev made-up-github https://github.com/owner/name y \
  "$phrase" made-up-client made-up-client-secret 'https://drive.google.com/drive/u/0/folders/made-up_folder?usp=sharing' y

check "each key is in its own file" eval 'secret_is cka.llm.api-key made-up-anthropic && secret_is cka.jev.api-key made-up-jev \
  && secret_is cka.workitem.github.token made-up-github && secret_is cka.capture.google-drive.client-id made-up-client \
  && secret_is cka.capture.google-drive.client-secret made-up-client-secret'
check "a password for signing in is made" grep -Eqx '[0-9a-f]{24}' "$secrets/cka.access.local-password"
check "a key for an assistant is made" grep -Eqx '[0-9a-f]{64}' "$secrets/cka.mcp.assistant-key"
check "only the owner can read the files" \
  eval '[ -z "$(find "$secrets" "$app/.env" -type f ! -perm 600)" ]'
for expected in CKA_PROVIDER_LLM=langchain4j CKA_PROVIDER_DECISION=jev CKA_PROVIDER_WORKITEM=github \
                CKA_PROVIDER_CAPTURE=google-drive GITHUB_ISSUES_REPOSITORY=owner/name \
                GOOGLE_DRIVE_FOLDER_ID=made-up_folder "CKA_TRIGGER_PHRASE=$phrase"; do
  check "Compose reads $expected" compose_reads "${expected%%=*}" "${expected#*=}"
done
check "Bash reads the same phrase" bash_reads CKA_TRIGGER_PHRASE "$phrase"
keys=(-e made-up-a -e made-up-j -e made-up-g -e made-up-cl -e "$(cat "$secrets"/cka.access.*)" -e "$(cat "$secrets"/cka.mcp.*)")
check "the warning says what is sent, and to whom" eval 'tr -s "\n " " " <"$app/shown" \
  | grep -q "CKA will send what is said in your meetings.* titles, and the descriptions .* to Anthropic, and to TypeSafe"'
check "no key is shown" not grep -Fq "${keys[@]}" "$app/shown"
check "no key is on a command line" \
  eval 'grep -q "sed.*owner/name" "$tmp/arguments" && ! grep -Fq "${keys[@]}" "$tmp/arguments"'
check "no key is in .env" not grep -q made-up-[ajgc] "$app/.env"
check "no key file is one that .env.example leaves out" \
  [ -z "$(for file in "$secrets"/*; do grep -q "data/secrets/${file##*/}" .env.example || echo "$file"; done)" ]
check "no key file is one that CKA does not read" \
  [ -z "$(for file in "$secrets"/*; do grep -rqF "${file##*/}" backend/src/main/java || echo "$file"; done)" ]
check "no setting is one that .env.example leaves out" \
  [ "$(cut -d= -f1 "$app/.env" | grep '^[A-Z]')" = "$(cut -d= -f1 .env.example | grep '^[A-Z]')" ]

# --- Again, with a blank line from an older .env.
echo GOOGLE_CLIENT_ID= >>"$app/.env"
remember
chmod 644 "$app/.env"
answer '' '' '' '' '' '' '' ''
check "a second run with only Enter changes nothing" unchanged
check "but others can no longer read an .env they could" [ -n "$(find "$app/.env" -perm 600)" ]
check "it does not ask Google again" [ "$(wc -l <"$app/consent-log")" -eq 1 ]
check "it does not say what is stored" not grep -q made-up-[ajgc] "$app/shown"
answer '' '' new-github
printf made-up-github >"$tmp/old"
check "a new key replaces the old one" secret_is cka.workitem.github.token new-github
cp "$tmp/old" "$secrets/cka.workitem.github.token"
check "and nothing else changes" unchanged

# --- Nothing is switched on without what it needs.
fresh
answer made-up-anthropic no '' made-up-github '' y made-up-client made-up-client-secret '' y
check "without a yes, nothing is sent to Anthropic" eval 'compose_reads CKA_PROVIDER_LLM none && compose_reads CKA_PROVIDER_DECISION none'
check "GitHub stays off without a repository" compose_reads CKA_PROVIDER_WORKITEM none
check "capture stays off without a folder" compose_reads CKA_PROVIDER_CAPTURE none
answer '' Yes
check "without a Jev key, Claude decides" eval 'compose_reads CKA_PROVIDER_LLM langchain4j && compose_reads CKA_PROVIDER_DECISION langchain4j'
echo CKA_PROVIDER_DECISION=none >>"$app/.env"
answer
check "with summaries on, tickets still need a yes" compose_reads CKA_PROVIDER_DECISION none

fresh
answer made-up-anthropic no made-up-jev made-up-github owner/name n '' made-up-client made-up-client-secret made-up_folder n
remember
answer
check "what was declined stays off, then and next time" eval 'unchanged && [ "$(grep "^CKA_PROVIDER_[CLDW]" "$app/.env" | cut -d= -f2 | sort -u)" = none ]'
check "a key that is not used is pointed out" grep -q "stored, but Claude decides" "$app/shown"
answer '' yes
check "a stored Jev key can still be switched on" compose_reads CKA_PROVIDER_DECISION jev

# --- A new Google client, and Google not approved at first.
fresh
answer '' '' '' '' '' first-client first-secret made-up_folder y
cp "$app/scripts/google-consent.sh" "$tmp/approving"
printf '#!/bin/sh\nexit 1\n' >"$app/scripts/google-consent.sh"
answer '' '' '' '' '' second-client '' '' y
check "a new client disconnects the old one" \
  eval 'compose_reads CKA_PROVIDER_CAPTURE none && [ ! -e "$secrets/cka.capture.google-drive.refresh-token" ]'
check "a new client does not keep the old one's secret" [ ! -e "$secrets/cka.capture.google-drive.client-secret" ]
answer '' '' '' '' '' '' second-secret '' y
check "a refusal from Google leaves capture off" compose_reads CKA_PROVIDER_CAPTURE none
cp "$tmp/approving" "$app/scripts/google-consent.sh"
answer '' '' '' '' '' '' '' '' y
check "the next run asks Google again" compose_reads CKA_PROVIDER_CAPTURE google-drive

# --- An answer CKA could not use is asked for again.
fresh
answer 'two words' '' '' '' github.com/name https://github.com/owner/name.git "duck's" 'back\slash' 'rubber duck'
check "a key with a space is refused" [ ! -e "$secrets/cka.llm.api-key" ]
check "a bad repository is asked for again" compose_reads GITHUB_ISSUES_REPOSITORY owner/name
check "a phrase .env cannot hold is asked for again" compose_reads CKA_TRIGGER_PHRASE 'rubber duck'

# --- An older .env, which held the keys. One line is written as Compose also accepts it, one is
# there twice, one is blank after a line that is not, and one key already has a file.
fresh
printf '%s\n' $'# caf\xe9' ' export LLM_API_KEY : "old-anthropic" ' 'GOOGLE_CLIENT_ID=first' 'GOOGLE_CLIENT_ID=old-client # mine' \
  'TYPESAFE_API_KEY=only-copy' 'TYPESAFE_API_KEY=' 'GITHUB_ISSUES_TOKEN=old-github' 'JIRA_TOKEN=old-jira' "CKA_LOCAL_PASSWORD='pa\$s w'" 'BACKEND_PORT=8081' >"$app/real.env"
ln -s real.env "$app/.env"
printf newer >"$secrets/cka.workitem.github.token"
answer
check "keys move out of an older .env" eval 'secret_is cka.llm.api-key old-anthropic && secret_is cka.capture.google-drive.client-id old-client && secret_is cka.workitem.jira.token old-jira'
check "a key that already has a file keeps it" secret_is cka.workitem.github.token newer
printf '%s\n' $'# caf\xe9' 'TYPESAFE_API_KEY=only-copy' 'TYPESAFE_API_KEY=' "CKA_LOCAL_PASSWORD='pa\$s w'" 'BACKEND_PORT=8081' >"$tmp/expected"
check "every other line stays, through a linked .env" eval '[ -L "$app/.env" ] && cmp -s "$app/real.env" "$tmp/expected"'
check "a password left in .env is not replaced" [ ! -e "$secrets/cka.access.local-password" ]

# --- The production profile refuses to start with either of CKA's own two.
fresh
echo SPRING_PROFILES_ACTIVE=production >"$app/.env"
answer
check "nothing is made for the production profile" [ -z "$(ls "$secrets")" ]
check "start.sh refuses production settings" not "$app/start.sh" >"$app/shown" 2>&1
check "it names the guide to follow" grep -q production-environment.md "$app/shown"

# --- A real terminal, which shows what is typed unless told not to.
fresh
check "a terminal does not show a key, and works again after Ctrl-C" python3 - "$app" <<'PY'
import os, pty, signal, sys, termios, time
signal.alarm(60)                      # rather than wait for ever for a question that never comes
pid, terminal = pty.fork()
if pid == 0:
    signal.signal(signal.SIGINT, signal.SIG_DFL)   # ignored in a check started in the background
    os.chdir(sys.argv[1])
    os.execv("./setup.sh", ["./setup.sh"])
echo_on = lambda: bool(termios.tcgetattr(terminal)[3] & termios.ECHO)
shown = b""
def until(text):
    global shown
    while text not in shown:
        shown += os.read(terminal, 1024)
    time.sleep(0.5)                   # the question is printed just before typing is hidden
until(b"Anthropic key")
hidden = not echo_on()
os.write(terminal, b"typed-key\n")
until(b"Type yes")
os.write(terminal, b"no\n")
until(b"TypeSafe key")
os.write(terminal, b"\x03")           # Ctrl-C
time.sleep(1)
sys.exit(not (hidden and echo_on() and b"typed-key" not in shown))
PY

# --- Without Docker, nothing is asked.
printf '#!/bin/sh\nexit 1\n' >"$tmp/bin/docker"
check "setup.sh stops if Docker is not running" \
  eval '! (cd "$app" && PATH="$tmp/bin:$PATH" ./setup.sh </dev/null >shown 2>&1) && grep -q "cannot use Docker" "$app/shown"'

# --- start.sh, with a `docker` that never starts anything. $fail makes `up` fail.
fresh
cat >"$tmp/bin/docker" <<'SH'
#!/bin/sh
echo "$*" >>asked
case "$*" in
  *printenv*) echo none ;;
  "volume rm"*) exit 1 ;;   # CKA must start even so
  "compose up"*) [ -d data/db ] && [ -d data/vault ] && [ -d data/demo ] || echo "no data folders"; [ -z "$fail" ] ;;
esac
SH
start() { (cd "$app" && PATH="$tmp/bin:$PATH" ./start.sh) >"$app/shown" 2>&1; }
says() { grep -q "$1" "$app/shown"; }
check "start.sh asks for setup.sh first" eval '! start && says setup.sh'
touch "$app/.env"
echo made-up | tee "$secrets/cka.access.local-password" >"$secrets/cka.llm.api-key"
check "start.sh makes the data folders before Docker can" eval 'start && ! says "no data"'
# Newer versions of Compose replace the container after every build, so the real run below cannot show this.
check "it stops the backend before starting it, so that new keys are read" \
  [ "$(grep -E ' (stop|up) ' "$app/asked" | cut -d' ' -f2,3 | tr '\n' ' ')" = "stop backend up -d " ]
check "it says where the password is" says "Sign in as local.*cka.access.local-password"
check "it says why something is off" \
  eval 'says "summaries, because CKA_PROVIDER_LLM is none" && says "GitHub tickets, because no key"'
check "a failed start is not reported as running" eval '! fail=1 start && ! says "is running"'

# --- start.sh for real, on the stack this suite is running.
docker compose exec -T frontend touch node_modules/from-before </dev/null
if ./start.sh >"$tmp/shown" 2>&1; then
  check "start.sh says where CKA is, once it is ready" \
    eval 'grep -q "http://localhost:${FRONTEND_PORT:-3000}$" "$tmp/shown" && healthy backend && healthy frontend'
  check "the front end has the new image's packages, not the ones from before" \
    docker compose exec -T frontend sh -c '[ -d node_modules/next ] && [ ! -e node_modules/from-before ]' </dev/null
  if [ "$(docker compose exec -T backend printenv CKA_PROVIDER_LLM </dev/null)" = none ]; then
    check "it names what is off" grep -q '^Off: summaries' "$tmp/shown"
  fi
else
  fail "start.sh failed:"; tail -20 "$tmp/shown"
fi

exit $(( FAILURES > 0 ))
