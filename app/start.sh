#!/usr/bin/env bash
# Builds and starts CKA, waits until it is ready, and says where it is and what is still off. Run
# setup.sh first. If CKA is already running, this restarts it, which signs everybody out.
set -euo pipefail
cd "$(dirname "$0")"   # app/

[ -f .env ] || { echo "Run ./app/setup.sh first."; exit 1; }
if grep -q '^SPRING_PROFILES_ACTIVE=.*production' .env; then
  echo "This starts the development version, and app/.env is for production. Follow \"Starting it\" in docs/production-environment.md."
  exit 1
fi
# Left to Docker, on Linux these would belong to root, and CKA could not write to them.
mkdir -p data/db data/vault data/demo

docker compose build
docker compose stop backend   # because it reads the keys only when it starts
# Docker fills the front end's package folder only when it makes it, so an old one would lack new packages.
docker compose rm -sf frontend
docker volume rm -f "$(docker compose config | sed -n 's/^name: //p')_frontend-node-modules" >/dev/null \
  || echo "Docker kept the front end's old packages, so its pages may not open. The reason is above."
docker compose up -d --wait \
  || { echo "CKA did not start. The reason is above, or near the end of: docker logs cka-backend"; exit 1; }

echo
echo "CKA is running at http://localhost:$(docker compose port frontend 3000 | sed 's/.*://')"
[ ! -s data/secrets/cka.access.local-password ] \
  || echo "Sign in as local. The password is in app/data/secrets/cka.access.local-password"

# off VARIABLE WHAT FILE...: says so if it is off, and whether any key that would do is stored.
off() {
  local value why="no key for it is in app/data/secrets" file
  value=$(docker compose exec -T backend printenv "$1" </dev/null || true)
  [[ $value =~ ^([Nn][Oo][Nn][Ee])?$ ]] || return 0
  for file in "${@:3}"; do [ ! -s "data/secrets/$file" ] || why="$1 is none in app/.env"; done
  echo "Off: $2, because $why. ./app/setup.sh can switch it on."
}
off CKA_PROVIDER_CAPTURE "capturing meetings" cka.capture.google-drive.refresh-token
off CKA_PROVIDER_LLM "summaries" cka.llm.api-key
off CKA_PROVIDER_DECISION "deciding which tickets were discussed" cka.llm.api-key cka.jev.api-key
off CKA_PROVIDER_WORKITEM "GitHub tickets" cka.workitem.github.token
