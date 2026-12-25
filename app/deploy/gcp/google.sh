# How the machine talks to Google: with its own account, whose key Google renews. Sourced by the other
# scripts here, and put before boot.sh in the machine's startup script.

metadata() { curl -fsS --retry 5 --retry-connrefused -m 10 -H 'Metadata-Flavor: Google' "http://metadata.google.internal/computeMetadata/v1/$1"; }

# curl, signed in. The token goes in on a file descriptor, because a command line is visible to every account.
google() {
  local token; token=$(metadata instance/service-accounts/default/token | jq -r .access_token) || return 1
  curl -sS --retry 3 -K <(printf 'header = "Authorization: Bearer %s"\n' "$token") "$@"
}

# Writes a secret to a file, or says that it has no value yet and returns 2. Anything else is a failure.
secret() { # its name, the file
  local project answer status
  project=$(metadata project/project-id) && answer=$(mktemp) || return 1
  status=$(google -m 30 -o "$answer" -w '%{http_code}' \
    "https://secretmanager.googleapis.com/v1/projects/$project/secrets/$1/versions/latest:access")
  case $status in
    # Without the line end of a pasted key. The write can fail, on a full disk.
    200) printf %s "$(jq -r .payload.data "$answer" | base64 -d | tr -d '\r')" >"$2" || { rm -f "$answer"; return 1; } ;;
    400 | 404) rm -f "$answer"; return 2 ;;   # it has none, or the newest is switched off
    *) echo "CKA: Secret Manager answered $status for $1" >&2; rm -f "$answer"; return 1 ;;
  esac
  rm -f "$answer"
}
