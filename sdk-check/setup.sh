#!/usr/bin/env bash
# Creates the org and app the SDK check uses, through the LoserGrid REST API, and prints the
# environment variables check.js needs. Safe to run again: it rotates the app credentials.
#
#   eval "$(./setup.sh)"        # then: npm run check
#
# Env (defaults in brackets): LG_URL [http://localhost:8080], LG_SUPERUSER_PASSWORD [superuser],
# LG_ORG [sdkcheck], LG_APP [sdkapp]
set -euo pipefail

URL="${LG_URL:-http://localhost:8080}"
PASSWORD="${LG_SUPERUSER_PASSWORD:-superuser}"
ORG="${LG_ORG:-sdkcheck}"
APP="${LG_APP:-sdkapp}"

json() { curl -sS -H 'Content-Type: application/json' "$@"; }

TOKEN=$(json "$URL/management/token" \
  -d "{\"grant_type\":\"password\",\"username\":\"superuser\",\"password\":\"$PASSWORD\"}" | jq -er .access_token)
AUTH="Authorization: Bearer $TOKEN"

# 4xx (already exists) is fine on re-runs.
json -H "$AUTH" "$URL/management/organizations" \
  -d "{\"organization\":\"$ORG\",\"username\":\"sdkadmin\",\"password\":\"sdkadmin-pw\"}" >&2 || true
json -H "$AUTH" "$URL/management/organizations/$ORG/apps" -d "{\"name\":\"$APP\"}" >&2 || true

CREDS=$(json -H "$AUTH" -X POST "$URL/management/orgs/$ORG/apps/$APP/credentials")
echo "export LG_URL='$URL'"
echo "export LG_ORG='$ORG'"
echo "export LG_APP='$APP'"
echo "export LG_CLIENT_ID='$(echo "$CREDS" | jq -er .data.credentials.client_id)'"
echo "export LG_CLIENT_SECRET='$(echo "$CREDS" | jq -er .data.credentials.client_secret)'"
