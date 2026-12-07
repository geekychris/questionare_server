#!/usr/bin/env bash
# Tests for register-access-app.sh with stub kubectl, ssh and curl on PATH.
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
S="$here/register-access-app.sh"
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
mkdir "$T/bin"
fails=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; fails=$((fails+1)); }
check() { if eval "$2"; then ok "$1"; else bad "$1"; fi; }

cat > "$T/bin/kubectl" <<'K'
#!/usr/bin/env bash
echo "kubectl $*" >> "$STUB/log"
case "$*" in
  *"create namespace"*) echo "kind: Namespace" ;;
  "apply -f -") cat >/dev/null ;;
  *"get secret"*"jsonpath"*) [ -f "$STUB/secret" ] && base64 < "$STUB/secret" | tr -d '\n' ;;
  *"get secret"*) [ -f "$STUB/secret" ] ;;
  *"create secret"*) cat > "$STUB/secret"; echo x >> "$STUB/creates" ;;
esac
K
cat > "$T/bin/ssh" <<'K'
#!/usr/bin/env bash
echo "ssh $*" >> "$STUB/log"
cat > "$STUB/sent"
printf '%s\n%s\n' "${CS_CODE:-200}" '{"id":"questionnaire"}'
K
cat > "$T/bin/curl" <<'K'
#!/usr/bin/env bash
echo "curl $*" >> "$STUB/log"
K
chmod +x "$T"/bin/*

run() { # run NAME args... ; env from caller; sets OUT ERR RC
  export STUB="$T/stub"; rm -rf "$STUB"; mkdir -p "$STUB"; : > "$STUB/log"
  PATH="$T/bin:$PATH" "$S" "$@" >"$T/out" 2>"$T/err"; RC=$?
  OUT="$(cat "$T/out")"; ERR="$(cat "$T/err")"
}

export OIDC_ZONE=hitorro.com
unset OIDC_PROXY_HTTPS_PORT OIDC_CLOUDSTACK_SSH

run --render
check "render exits 0" '[ $RC = 0 ]'
check "render JSON fields" 'printf %s "$OUT" | python3 -c "
import json,sys; d=json.load(sys.stdin)
assert d[\"name\"]==\"Questionnaire\" and d[\"routes\"]==[\"survey\"] and d[\"public\"] is False
assert d[\"roles\"]==[\"admin\",\"creator\",\"respondent\"] and \"secretSha256\" not in d"'
check "render contacts nothing" '[ ! -s "$STUB/log" ]'
check "port 443: oidc+legacy redirect, one post-logout" 'printf %s "$OUT" | python3 -c "
import json,sys; d=json.load(sys.stdin)
assert d[\"redirectUris\"]==[\"https://survey.hitorro.com/login/oauth2/code/oidc\",\"https://survey.hitorro.com/login/oauth2/code/cloudstack\"]
assert d[\"postLogoutRedirectUris\"]==[\"https://survey.hitorro.com/\"]"'
OIDC_PROXY_HTTPS_PORT=8443 run --render
check "port 8443 adds :8443 variants" 'printf %s "$OUT" | python3 -c "
import json,sys; d=json.load(sys.stdin)
b=\"https://survey.hitorro.com\"; c=\"/login/oauth2/code/\"
assert d[\"redirectUris\"]==[b+c+\"oidc\",b+c+\"cloudstack\",b+\":8443\"+c+\"oidc\",b+\":8443\"+c+\"cloudstack\"]
assert d[\"postLogoutRedirectUris\"][1]==\"https://survey.hitorro.com:8443/\""'

OIDC_ZONE= run --render
check "missing zone fails before any command" '[ $RC != 0 ] && [ ! -s "$STUB/log" ]'
OIDC_ZONE='a b;x' run --render
check "malformed zone fails" '[ $RC != 0 ] && [ ! -s "$STUB/log" ]'
OIDC_PROXY_HTTPS_PORT=abc run --render
check "malformed port fails" '[ $RC != 0 ] && [ ! -s "$STUB/log" ]'
run --bogus
check "unknown flag exits 2" '[ $RC = 2 ]'

export OIDC_CLOUDSTACK_SSH=cs.example
run
check "full run exits 0" '[ $RC = 0 ]'
SECRET="$(cat "$STUB/secret")"
check "secret made once, 43 chars" '[ "$(wc -l < "$STUB/creates")" = 1 ] && [ ${#SECRET} = 43 ]'
want="$(printf %s "$SECRET" | sha256sum | cut -d' ' -f1)"
check "sent body has secretSha256 = hash of stored secret" 'python3 -c "
import json,sys; d=json.load(open(sys.argv[1])); assert d[\"secretSha256\"]==sys.argv[2] and d[\"name\"]==\"Questionnaire\"" "$STUB/sent" "$want"'
leak=0
for f in "$T/out" "$T/err" "$STUB/log" "$STUB/sent"; do grep -qF "$SECRET" "$f" && leak=1; done
check "secret appears nowhere in stdout, stderr, argv or body" '[ $leak = 0 ]'

# Existing secret is kept.
export STUB="$T/stub"; rm -rf "$STUB"; mkdir -p "$STUB"; printf existing-value > "$STUB/secret"; : > "$STUB/log"
PATH="$T/bin:$PATH" "$S" >/dev/null 2>&1; rc=$?
check "existing secret not recreated" '[ $rc = 0 ] && [ ! -e "$STUB/creates" ]'
check "hash is of the existing value" 'grep -q "$(printf existing-value | sha256sum | cut -d" " -f1)" "$STUB/sent"'

CS_CODE=404 run; check "404 fails with its own message" '[ $RC != 0 ] && grep -q "/v1/access yet" <<<"$ERR"'
CS_CODE=500 run; check "500 fails with its own message" '[ $RC != 0 ] && grep -q "HTTP 500" <<<"$ERR"'
unset OIDC_CLOUDSTACK_SSH
run; check "register without OIDC_CLOUDSTACK_SSH fails before commands" '[ $RC != 0 ] && [ ! -s "$STUB/log" ]'

check "W2: no echo/printf of the secret value, no set -x" '! grep -nE "set -[a-z]*x|(echo|printf)[^|]*(\$secret|\$\{secret|client_secret)" "$S" | grep -v "not shown"'

[ $fails = 0 ] && echo "all passed" || { echo "$fails failed"; exit 1; }
