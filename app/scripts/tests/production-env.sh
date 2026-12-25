# Made-up settings for a throwaway production stack, written to $WORK/env and exported. Sourced by
# verify-production.sh and verify-backup.sh, which set WORK, HOST, HTTPS_PORT and HTTP_PORT first.

# The identity provider is made up, because production refuses to start without one. Naming each address
# stops Spring looking it up. Its ID and secret are in files, as on a server.
cat >"$WORK/env" <<ENV
CKA_ENV_FILE=$WORK/env
CKA_HOSTNAME=$HOST
CKA_HTTP_PORT=127.0.0.1:$HTTP_PORT
CKA_HTTPS_PORT=127.0.0.1:$HTTPS_PORT
CKA_DATA_FOLDER=$WORK/data
CKA_KEYS_FOLDER=$WORK/keys
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_SCOPE=openid,email
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_AUTHORIZATION_GRANT_TYPE=authorization_code
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_REDIRECT_URI={baseUrl}/login/oauth2/code/{registrationId}
SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_COMPANY_AUTHORIZATION_URI=https://identity.invalid/authorize
SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_COMPANY_TOKEN_URI=https://identity.invalid/token
SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_COMPANY_JWK_SET_URI=https://identity.invalid/keys
SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_COMPANY_USER_NAME_ATTRIBUTE=email
ENV

# Exported as well, because Compose prefers an exported value: without this, a CKA_DATA_FOLDER set in
# your shell would send this check's data into your real folder.
set -a; source "$WORK/env"; set +a

# Private, and the containers' account's, as on a server. So a container has to make and remove them.
docker run --rm -v "$WORK:/work" alpine:3 sh -c 'umask 077 && mkdir /work/keys && cd /work/keys &&
  printf id-from-a-file >spring.security.oauth2.client.registration.company.client-id &&
  printf made-up-for-this-check >spring.security.oauth2.client.registration.company.client-secret &&
  chown -R 1000:1000 .'
