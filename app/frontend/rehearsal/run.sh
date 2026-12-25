#!/usr/bin/env bash
# Performs the demo script against the whole stack, with stand-ins for Google, GitHub, Anthropic and TypeSafe.
# Pictures go to app/frontend/test-results/pictures. For CI: it needs a checkout that has never held a real CKA.
#
# A script, because no JUnit test can start the stack: this proves that the parts work together as a person
# would use them, and not only one at a time.
set -euo pipefail
cd "$(dirname "$0")/../.."   # app/

if [ "${GITHUB_ACTIONS:-}" != true ] || [ -e .env ] || [ -e data ]; then
  echo "This is for GitHub's CI. It writes made-up keys to app/.env and app/data, so it runs only where neither is there."
  exit 1
fi

mkdir -p data/db data/vault data/demo data/secrets
chmod -R o+rwX backend frontend data   # as verify-acceptance.sh does, for the containers' account

cp .env.example .env
cat >>.env <<'TXT'
CKA_DEMO_MODE=true
DB_PATH=/data/demo/cka.db
VAULT_PATH=/data/demo/vault
CKA_PROVIDER_CAPTURE=google-drive
GOOGLE_DRIVE_FOLDER_ID=watched
CAPTURE_POLL_INTERVAL_SECONDS=5
CKA_PROVIDER_LLM=langchain4j
CKA_PROVIDER_DECISION=jev
CKA_PROVIDER_WORKITEM=github
GITHUB_ISSUES_REPOSITORY=acme/cka-demo
TXT
secret() { printf %s "$2" >"data/secrets/$1"; chmod o+r "data/secrets/$1"; }
secret cka.access.local-password rehearsal-only
secret cka.capture.google-drive.client-id rehearsal
secret cka.capture.google-drive.client-secret rehearsal
secret cka.capture.google-drive.refresh-token rehearsal
secret cka.llm.api-key rehearsal
secret cka.jev.api-key rehearsal
secret cka.workitem.github.token rehearsal-github

certificates=frontend/rehearsal/certificates
trusted=$certificates/com/google/api/client/googleapis/google.p12
mkdir -p "$(dirname $trusted)"
names=DNS:oauth2.googleapis.com,DNS:www.googleapis.com,DNS:api.anthropic.com,DNS:api.typesafe.ai,DNS:api.github.com
openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj /CN=cka-rehearsal -addext "subjectAltName=$names" \
  -keyout $certificates/key.pem -out $certificates/cert.pem 2>/dev/null
keytool -importcert -noprompt -alias rehearsal -file $certificates/cert.pem \
  -keystore $trusted -storetype PKCS12 -storepass notasecret
chmod -R o+rX $certificates

# Its own name, so that the "down -v" below can never empty a real CKA's volumes.
export COMPOSE_PROJECT_NAME=cka-rehearsal
export COMPOSE_FILE="${COMPOSE_FILE:-docker-compose.yml}:frontend/rehearsal/docker-compose.yml"
trap 'docker compose logs --no-color >frontend/test-results/stack.log 2>&1 || true; docker compose down -v >/dev/null 2>&1' EXIT
mkdir -p frontend/test-results
# Downloading images can fail for reasons of its own, as verify-acceptance.sh explains.
docker compose build || docker compose build
for _ in 1 2 3; do docker compose up -d --wait && break; done
curl -fsS localhost:8080/actuator/health >/dev/null

(cd frontend && npx playwright test --config rehearsal)
