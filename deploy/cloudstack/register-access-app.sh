#!/usr/bin/env bash
# deploy/cloudstack/register-access-app.sh — register Questionnaire as an OIDC
# client of the site's cloud-stack Access service (cloud-stack docs/ACCESS.md,
# docs/APP_SIGN_IN.md section 5).
#
# The client secret is made in the app's own cluster (Secret
# questionnaire/questionnaire-oidc, key client-secret) if it is not there yet.
# It is never printed, never put on a command line, never written to a file;
# only its SHA-256 is sent to cloud-stack.
set -euo pipefail

CLIENT_ID=questionnaire
ROUTE=survey
NS="${QUESTIONNAIRE_NAMESPACE:-questionnaire}"
SECRET=questionnaire-oidc

usage() {
  cat <<'U'
usage: register-access-app.sh [--render | --help]

  (none)     make the client secret in the app's cluster if absent, then PUT
             the client (JSON plus the secret's SHA-256) to the site's cloud-stack
  --render   print the client JSON and stop; contacts nothing

Settings (environment):
  OIDC_ZONE                  the site's zone; the issuer is https://auth.$OIDC_ZONE (required)
  OIDC_PROXY_HTTPS_PORT      the proxy's HTTPS port (443; Belmont's mp2: 8443)
  QUESTIONNAIRE_NAMESPACE    namespace of the app (questionnaire)
  APP_SSH                    ssh target of a host with the app's cluster (default: kubectl runs here)
  APP_KUBECTL                kubectl there (kubectl)
  OIDC_CLOUDSTACK_SSH        ssh target of the host running cloud-stack (required to register)
  OIDC_CLOUDSTACK_SSH_OPTS   extra ssh options for it
  OIDC_CLOUDSTACK_KUBECTL    its kubectl (kubectl)
  OIDC_CLOUDSTACK_NAMESPACE  cloud-stack's namespace (cloudstack)
U
}

die() { echo "register-access-app: $*" >&2; exit 1; }

settings() {
  [ -n "${OIDC_ZONE:-}" ] || die "OIDC_ZONE is not set (the site's public zone, e.g. hitorro.com)"
  [[ "$OIDC_ZONE" =~ ^[a-z0-9.-]+$ ]] || die "OIDC_ZONE must be a DNS zone: $OIDC_ZONE"
  PORT="${OIDC_PROXY_HTTPS_PORT:-443}"
  [[ "$PORT" =~ ^[0-9]+$ ]] || die "OIDC_PROXY_HTTPS_PORT must be a port: $PORT"
  [[ "$NS" =~ ^[a-z0-9-]+$ ]] || die "QUESTIONNAIRE_NAMESPACE must be a namespace name: $NS"
}

client_json() {
  local base="https://$ROUTE.$OIDC_ZONE" redirect logout
  # The app's callback is /login/oauth2/code/oidc; the legacy one stays registered
  # so rolling back to the previous image still signs in (matches cloud-stack
  # deploy/questionnaire/deploy.sh). TODO(CS-279): drop it once verified everywhere.
  redirect="\"$base/login/oauth2/code/oidc\",\"$base/login/oauth2/code/cloudstack\""
  logout="\"$base/\""
  if [ "$PORT" != 443 ]; then
    redirect+=",\"$base:$PORT/login/oauth2/code/oidc\",\"$base:$PORT/login/oauth2/code/cloudstack\""
    logout+=",\"$base:$PORT/\""
  fi
  printf '{"name":"Questionnaire","roles":["admin","creator","respondent"],"routes":["%s"],"redirectUris":[%s],"postLogoutRedirectUris":[%s],"public":false}\n' \
    "$ROUTE" "$redirect" "$logout"
}

# app_run 'script': runs a script where the app's cluster is.
app_run() {
  if [ -n "${APP_SSH:-}" ]; then
    # shellcheck disable=SC2086
    ssh -o ConnectTimeout=15 ${APP_SSH_OPTS:-} "$APP_SSH" "bash -c $(printf '%q' "$1")"
  else
    bash -c "$1"
  fi
}

# make_secret: Secret NS/SECRET, key client-secret, 32 random bytes base64url,
# made on the app's cluster only if absent. The value flows through a pipe.
make_secret() {
  app_run "set -e; K='${APP_KUBECTL:-kubectl}'; NS='$NS'; N='$SECRET'
    \$K create namespace \"\$NS\" --dry-run=client -o yaml | \$K apply -f - >/dev/null
    if ! \$K -n \"\$NS\" get secret \"\$N\" >/dev/null 2>&1; then
      openssl rand -base64 32 | tr '+/' '-_' | tr -d '=\n' |
        \$K -n \"\$NS\" create secret generic \"\$N\" --from-file=client-secret=/dev/stdin >/dev/null
      echo 'made the client secret '\"\$NS/\$N\"' (not shown)'
    fi"
}

# secret_hash: the SHA-256 of the client secret, computed where the Secret is.
secret_hash() {
  app_run "set -o pipefail; ${APP_KUBECTL:-kubectl} -n '$NS' get secret '$SECRET' -o jsonpath='{.data.client-secret}' | base64 -d | sha256sum | cut -d' ' -f1"
}

register() {
  local json hash body out code ckubectl cns
  [ -n "${OIDC_CLOUDSTACK_SSH:-}" ] || die "OIDC_CLOUDSTACK_SSH is not set: the host running this site's cloud-stack"
  ckubectl="${OIDC_CLOUDSTACK_KUBECTL:-kubectl}"
  cns="${OIDC_CLOUDSTACK_NAMESPACE:-cloudstack}"
  json="$(client_json)"
  make_secret
  hash="$(secret_hash)" || die "couldn't read the client secret $NS/$SECRET"
  [[ "$hash" =~ ^[0-9a-f]{64}$ ]] || die "couldn't read the client secret $NS/$SECRET"
  body="${json%\}},\"secretSha256\":\"$hash\"}"
  # shellcheck disable=SC2086
  out="$(printf '%s' "$body" | ssh -o ConnectTimeout=15 ${OIDC_CLOUDSTACK_SSH_OPTS:-} "$OIDC_CLOUDSTACK_SSH" "bash -c $(printf '%q' "$ckubectl -n '$cns' exec -i deploy/cloudstack-api -c api -- sh -c 'curl -sS -o /tmp/oidc-app.json -w \"%{http_code}\" -X PUT -H \"Authorization: Bearer \$API_BEARER_TOKEN\" -H \"Content-Type: application/json\" --data-binary @- http://127.0.0.1:8080/v1/access/apps/$CLIENT_ID; echo; head -c 400 /tmp/oidc-app.json; rm -f /tmp/oidc-app.json'")")" ||
    die "couldn't reach the site's cloud-stack on $OIDC_CLOUDSTACK_SSH to register $CLIENT_ID"
  code="$(printf '%s\n' "$out" | head -1)"
  case "$code" in
    200) echo "registered OIDC client $CLIENT_ID with the site's cloud-stack (issuer https://auth.$OIDC_ZONE)" ;;
    404) die "the site's cloud-stack doesn't know /v1/access yet (update it first): $(printf '%s\n' "$out" | tail -1)" ;;
    *) die "registering $CLIENT_ID failed (HTTP $code): $(printf '%s\n' "$out" | tail -1)" ;;
  esac
}

case "${1:-}" in
  -h|--help) usage ;;
  --render) [ $# -eq 1 ] || { usage >&2; exit 2; }; settings; client_json ;;
  "") settings; register ;;
  *) usage >&2; exit 2 ;;
esac
