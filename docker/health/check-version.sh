#!/bin/sh
set -eu
: "${VERSION_PROBE_MERCHANT:?Set an enabled version merchant for readiness}"
: "${VERSION_PROBE_PLATFORM:?Set the platform of a published readiness version}"
: "${VERSION_PROBE_CHANNEL:?Set the channel of a published readiness version}"
encode() {
    printf '%s' "$1" | od -An -tx1 -v | awk '{for(i=1;i<=NF;i++) printf "%%%s", toupper($i)}'
}
base=${1:-http://127.0.0.1:8080}
body=$(wget -q -T 6 -O - --header "X-Merchant-No: $VERSION_PROBE_MERCHANT" \
    "$base/api/v1/version?platform=$(encode "$VERSION_PROBE_PLATFORM")&channel=$(encode "$VERSION_PROBE_CHANNEL")")
# The client API also returns HTTP 200 for business/dependency errors.
case "$body" in '{"code":0,"message":"success","data":{'*) ;; *) exit 1 ;; esac
case "$body" in *'"package":'*) ;; *) exit 1 ;; esac
case "$body" in *'"hot":'*) ;; *) exit 1 ;; esac
case "$body" in *'"package":{'*|*'"hot":{'*) ;; *) exit 1 ;; esac
printf '%s\n' "$body" | grep -Eq '"version":"[^"]*[^"[:space:]][^"]*"'
if [ "${2:-}" = "--json" ]; then printf '%s\n' "$body"; fi
