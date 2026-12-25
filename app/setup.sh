#!/usr/bin/env bash
# Asks for the keys CKA needs and stores them. Then start.sh starts CKA. Needs only Docker.
#
# Each key goes in a file of its own in data/secrets, and is never shown. Other settings go in .env.
# Run it again to add or replace something: Enter keeps what is there. Each answer is saved at once,
# so stopping half-way loses nothing.
set -euo pipefail
cd "$(dirname "$0")"   # app/
umask 077              # so that every file made here is readable by its owner only
export LC_ALL=C        # so that sed accepts any bytes in .env

docker info >/dev/null || { echo "CKA cannot use Docker. Install or start it, then run this again."; exit 1; }
docker compose version >/dev/null 2>&1 || { echo "This needs Docker Compose, version 2."; exit 1; }
[ "$(uname)" != Linux ] || [ "$(id -u)" = 1000 ] \
  || echo "On Linux, CKA works only for account number 1000 so far, and yours is $(id -u)."

# Left to Docker, on Linux the last three would belong to root, and CKA could not write to them.
mkdir -p data/secrets data/db data/vault data/demo
[ -f .env ] || cp .env.example .env
env=$(realpath .env)   # the file itself, where .env is a link
chmod 600 "$env"

terminal=$(stty -g 2>/dev/null || true)   # Ctrl-C at a hidden question can leave the terminal silent
trap 'rm -f "$env.setup.local" data/.new-secret; [ -z "$terminal" ] || stty "$terminal"' EXIT

# --- Files. Bash ignores `set -e` in a function called from an `if`, hence the exits.

# The ways a person might write NAME's line that Compose accepts.
line() { echo "^[[:space:]]*(export[[:space:]]+)?$1[[:space:]]*[=:]"; }

# NAME's value as Compose reads it. The last line wins.
setting() {
  local value
  value=$(grep -E "$(line "$1")" "$env" | tail -1 | sed -E 's/^[^=:]*[=:][[:space:]]*//; s/[[:space:]]+$//') || true
  case $value in
    \'*) value=${value#\'}; value=${value%%\'*} ;;
    \"*) value=${value#\"}; value=${value%%\"*} ;;
    \#*) value= ;;
    *) value=${value%%[[:space:]]#*} ;;
  esac
  printf %s "$value"
}

# Applies a sed instruction to a copy that then replaces .env, so stopping half-way leaves the old one.
edit_env() {
  sed -E "$1" "$env" >"$env.setup.local" && mv -f "$env.setup.local" "$env" || { echo "Could not write .env."; exit 1; }
}

# Single quotes, because Compose and Bash both read .env and both take what is inside literally.
set_setting() {
  grep -Eq "$(line "$1")" "$env" || printf '\n%s=\n' "$1" >>"$env"
  edit_env "s#$(line "$1").*#$1='$(sed 's/[&#]/\\&/g' <<<"$2")'#"
}

# printf is part of Bash, so the key is on no command line, where `ps` would show it to every account.
store() {
  printf %s "$2" >data/.new-secret && mv -f data/.new-secret "data/secrets/$1" \
    || { echo "Could not write data/secrets/$1."; exit 1; }
}

have() { [ -s "data/secrets/$1" ]; }
off() { [[ $(setting "$1") =~ ^([Nn][Oo][Nn][Ee])?$ ]]; }

# --- Questions. At the end of piped answers, every one counts as Enter, or as no.

# ask_key FILE LABEL. Succeeds if a new key was typed.
ask_key() {
  local value state="Enter to skip"
  have "$1" && state="set, Enter to keep"
  while true; do
    printf '%s, hidden as you type (%s): ' "$2" "$state"
    read -rs value || true
    echo
    [ -n "$value" ] || return 1
    [[ $value =~ ^[[:graph:]]+$ ]] && break
    echo "  A key has no spaces or special characters. Try again."
  done
  store "$1" "$value"
}

# ask_setting NAME LABEL PATTERN. The pattern's second group is what gets stored.
ask_setting() {
  local value now state="Enter to skip"
  now=$(setting "$1")
  [ -z "$now" ] || state="$now, Enter to keep"
  while true; do
    printf '%s (%s): ' "$2" "$state"
    read -r value || true
    [ -n "$value" ] || return 0
    value=${value%/} value=${value%.git}   # as in an address copied from GitHub
    [[ $value =~ $3 ]] && break
    echo "  That is not in the form CKA needs. Try again."
  done
  set_setting "$1" "${BASH_REMATCH[2]}"
}

yes() {
  local answer
  printf '%s [y/N]: ' "$1"
  read -r answer || true
  [[ $answer =~ ^[Yy]([Ee][Ss])?$ ]]
}

# Asked once a run, and only when something that sends meetings away is about to be switched on.
agreed=
agree() {
  if [ -z "$agreed" ]; then
    cat <<'TXT'

  READ THIS FIRST. CKA will send what is said in your meetings, with the names of whoever said it,
  your tickets' titles, and the descriptions of the open ones, to Anthropic, and to TypeSafe if you
  gave its key. Make sure your organisation allows that.
TXT
    printf '  Type yes to agree: '
    read -r agreed || true
    agreed=${agreed:-no}
  fi
  [[ $agreed =~ ^[Yy][Ee][Ss]$ ]] || { echo "  Nothing more was switched on."; return 1; }
}

# --- Keys that an older .env holds, where `docker inspect` shows them.

while read -r name file; do
  value=$(setting "$name")
  if [ -z "$value" ]; then
    continue
  elif have "$file"; then
    echo "Removed $name from .env. CKA was already using data/secrets/$file instead."
  elif [[ $value =~ [^A-Za-z0-9_./+=:~@%,-] ]]; then
    echo "$name stays in .env, because it has unusual characters. It still works."
    continue
  else
    store "$file" "$value"
    echo "Moved $name from .env to data/secrets/$file."
  fi
  edit_env "/$(line "$name")/d"
done <<'KEYS'
LLM_API_KEY cka.llm.api-key
TYPESAFE_API_KEY cka.jev.api-key
GITHUB_ISSUES_TOKEN cka.workitem.github.token
JIRA_TOKEN cka.workitem.jira.token
GOOGLE_CLIENT_ID cka.capture.google-drive.client-id
GOOGLE_CLIENT_SECRET cka.capture.google-drive.client-secret
GOOGLE_REFRESH_TOKEN cka.capture.google-drive.refresh-token
CKA_LOCAL_PASSWORD cka.access.local-password
KEYS

# --- CKA's own two, which nobody has to choose. The production profile refuses to start with either.

if [[ $(setting SPRING_PROFILES_ACTIVE) != *production* ]]; then
  random() { od -An -N "$1" -tx1 /dev/urandom | tr -d ' \n'; }
  if ! have cka.access.local-password && [ -z "$(setting CKA_LOCAL_PASSWORD)" ]; then
    store cka.access.local-password "$(random 12)"
    echo "Made your password for signing in to CKA: it is in app/data/secrets/cka.access.local-password"
  fi
  if ! have cka.mcp.assistant-key; then
    store cka.mcp.assistant-key "$(random 32)"
    echo "Made a key for your own AI assistant: it is in app/data/secrets/cka.mcp.assistant-key"
  fi
fi

# --- What needs an account somewhere else.

cat <<'TXT'

docs/setup.md explains each of these, step by step.

1 of 5. Summaries, by Claude
  Make a key at https://platform.claude.com/settings/keys
TXT
ask_key cka.llm.api-key "Anthropic key" || true
if off CKA_PROVIDER_LLM && have cka.llm.api-key && agree; then set_setting CKA_PROVIDER_LLM langchain4j; fi

cat <<'TXT'

2 of 5. Which tickets a meeting discussed
  Claude decides, unless you have a key for Jev from https://typesafe.ai
TXT
if ask_key cka.jev.api-key "TypeSafe key" || { off CKA_PROVIDER_DECISION && have cka.jev.api-key; }; then
  if [ "$(setting CKA_PROVIDER_DECISION)" != jev ] && agree; then set_setting CKA_PROVIDER_DECISION jev; fi
elif off CKA_PROVIDER_DECISION && ! off CKA_PROVIDER_LLM && agree; then
  set_setting CKA_PROVIDER_DECISION langchain4j
fi
if have cka.jev.api-key && [ "$(setting CKA_PROVIDER_DECISION)" != jev ]; then
  echo "  Your TypeSafe key is stored, but Claude decides. For Jev, run this again and type the key again."
fi

cat <<'TXT'

3 of 5. Tickets, in GitHub
  Make a token at https://github.com/settings/personal-access-tokens/new
  Give it only the one repository, and only the permission Issues: Read and write.
TXT
ask_key cka.workitem.github.token "GitHub token" || true
ask_setting GITHUB_ISSUES_REPOSITORY "Repository, as owner/name" \
  '^(https://github\.com/)?([A-Za-z0-9_-]+/[A-Za-z0-9._-]+)$'
repository=$(setting GITHUB_ISSUES_REPOSITORY)
if off CKA_PROVIDER_WORKITEM && have cka.workitem.github.token && [ -n "$repository" ] \
  && yes "Let CKA read the issues in $repository, comment on those a meeting discussed, and close one when you approve it?"; then
  set_setting CKA_PROVIDER_WORKITEM github
fi

cat <<'TXT'

4 of 5. The phrase that asks for a change
  Said with a ticket's number: "for the rubber duck, close 142". Pick one nobody says by accident,
  with no apostrophe or backslash.
TXT
ask_setting CKA_TRIGGER_PHRASE "Phrase" "^()([^'\\\\[:cntrl:]]+)\$"

cat <<'TXT'

5 of 5. Meetings, from Google Drive
  - at https://console.cloud.google.com/auth/overview/personal make a client of the type
    "Desktop app". It has the ID and secret, and works for your account only. The guide says how
    to make one that colleagues can use
  - in the same project, switch on the Google Drive API
  Then open the folder in Drive and copy its address. CKA reads every meeting already in it, so begin
  with a new, empty one. Meet's own is "Google Meet".
TXT
google=cka.capture.google-drive
# Google's permission belongs to one client, so with another it is asked for again. Until then capture
# stays off, because the backend does not start with it on and no permission.
disconnect() {
  off CKA_PROVIDER_CAPTURE || set_setting CKA_PROVIDER_CAPTURE none
  rm -f data/secrets/$google.refresh-token
}
if ask_key $google.client-id "Client ID"; then
  disconnect
  rm -f data/secrets/$google.client-secret   # the old client's
fi
if ask_key $google.client-secret "Client secret"; then disconnect; fi
ask_setting GOOGLE_DRIVE_FOLDER_ID "Folder's address" \
  '^(https://drive\.google\.com/.*/folders/)?([A-Za-z0-9_-]+)([/?].*)?$'
if ! have $google.refresh-token && have $google.client-id && have $google.client-secret; then
  echo "Connecting to Google. The first time takes a few minutes."
  scripts/google-consent.sh || echo "Google is not connected. To try again, run this again."
fi
if off CKA_PROVIDER_CAPTURE && have $google.refresh-token && [ -n "$(setting GOOGLE_DRIVE_FOLDER_ID)" ] \
  && yes "Let CKA read the meetings in that folder?"; then
  set_setting CKA_PROVIDER_CAPTURE google-drive
fi

echo
echo "Saved. To start CKA, or to apply what you changed, run ./app/start.sh"
