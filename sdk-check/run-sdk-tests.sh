#!/usr/bin/env bash
# Runs the Usergrid Node.js SDK's own mocha suite (it targets a live server) against LoserGrid.
#
# The SDK's tests are written for the Usergrid "sandbox": they expect the guest role to be allowed
# everything, and they remove and re-add that permission themselves. So this script uses a
# dedicated app (LG_TEST_APP, default sdktests-<epoch seconds>) and grants guest
# "get,post,put,delete:/**" there. Do not point it at an app that holds real data.
#
#   eval "$(./setup.sh)" && ./run-sdk-tests.sh
#
# Needs the same env as check.js. Set LG_TRACE=1 to print every HTTP error response
# (see mocha-trace.js). The SDK is unpacked into a throw-away directory (npm install
# --ignore-scripts); nothing is written to this directory.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
: "${LG_URL:?run: eval \"\$(./setup.sh)\"}" "${LG_ORG:?}" "${LG_CLIENT_ID:?}" "${LG_CLIENT_SECRET:?}"
APP="${LG_TEST_APP:-sdktests-$(date +%s)}"   # a fresh app per run: the tests leave data behind
SDK_VERSION="$(node -p "require('$HERE/package.json').dependencies.usergrid")"

json() { curl -sS -H 'Content-Type: application/json' "$@"; }
TOKEN=$(json "$LG_URL/management/token" \
  -d "{\"grant_type\":\"password\",\"username\":\"superuser\",\"password\":\"${LG_SUPERUSER_PASSWORD:-superuser}\"}" | jq -er .access_token)
AUTH="Authorization: Bearer $TOKEN"
json -H "$AUTH" "$LG_URL/management/organizations/$LG_ORG/apps" -d "{\"name\":\"$APP\"}" >/dev/null || true
CREDS=$(json -H "$AUTH" -X POST "$LG_URL/management/orgs/$LG_ORG/apps/$APP/credentials")
CID=$(echo "$CREDS" | jq -er .data.credentials.client_id)
CSECRET=$(echo "$CREDS" | jq -er .data.credentials.client_secret)
# Sandbox permissions (the SDK's auth tests delete and re-add this one).
json -H "$AUTH" "$LG_URL/$LG_ORG/$APP/roles/guest/permissions" \
  -d '{"permission":"get,post,put,delete:/**"}' >/dev/null

# The suite expects this user to exist (on the Usergrid sandbox it is a fixture).
json -H "$AUTH" "$LG_URL/$LG_ORG/$APP/users" \
  -d '{"username":"authtest","email":"authtest@test.com","password":"P@ssw0rd"}' >/dev/null

# ...and so does a seeded collection (the sandbox has one; the tests read it without creating it).
for i in $(seq 1 30); do
  json -H "$AUTH" "$LG_URL/$LG_ORG/$APP/nodejs?sync=true" \
    -d "{\"name\":\"seed$i\",\"color\":\"black\",\"index\":$i}" >/dev/null
done

for n in testClientConnectOne testClientConnectTwo testEntityConnectOne testEntityConnectTwo; do
  json -H "$AUTH" "$LG_URL/$LG_ORG/$APP/nodejs?sync=true" -d "{\"name\":\"$n\"}" >/dev/null
done

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
cd "$WORK"
npm pack "usergrid@$SDK_VERSION" --silent >/dev/null
tar xzf usergrid-*.tgz
cd package
node -e '
const fs = require("fs"), p = JSON.parse(fs.readFileSync("package.json"));
p.dependencies["url-join"] = "0.0.1";   // the SDK is from 2016: url-join 5+ is ESM only, and 4.x drops the leading slash its tests expect
p.devDependencies.mocha = "5.2.0";              // the SDK detects mocha by the script name
p.devDependencies.should = "13.2.3";
fs.writeFileSync("package.json", JSON.stringify(p, null, 2));
const [url, org, app, id, secret] = process.argv.slice(1);
fs.writeFileSync("tests/config.test.json", JSON.stringify({ losergrid: {
  orgId: org, appId: app, baseUrl: url, clientId: id, clientSecret: secret,
  test: { collection: "nodejs", email: "authtest@test.com", password: "P@ssw0rd", username: "authtest" } } }));
' "$LG_URL" "$LG_ORG" "$APP" "$CID" "$CSECRET"
npm install --ignore-scripts --no-audit --no-fund --loglevel=error >/dev/null
node node_modules/mocha/bin/mocha tests --timeout 15000 --require "$HERE/mocha-trace.js" "$@" --target=losergrid
