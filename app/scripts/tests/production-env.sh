# Made-up settings for a throwaway production stack, written to $WORK/env and exported. Sourced by
# verify-production.sh and verify-backup.sh, which set WORK, HOST, HTTPS_PORT and HTTP_PORT first.

# The identity provider is made up. Until T26's sign-in is merged nothing reads it; from then on
# production refuses to start without one. Naming each address stops Spring looking it up.
cat >"$WORK/env" <<ENV
CKA_ENV_FILE=$WORK/env
CKA_HOSTNAME=$HOST
CKA_HTTP_PORT=127.0.0.1:$HTTP_PORT
CKA_HTTPS_PORT=127.0.0.1:$HTTPS_PORT
CKA_DATA_FOLDER=$WORK/data
RABBITMQ_USER=check
RABBITMQ_PASS=made-up-for-this-check
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_CLIENT_ID=check
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_CLIENT_SECRET=made-up-for-this-check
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
