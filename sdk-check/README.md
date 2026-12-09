# SDK check: an Apache Usergrid client against Losergrid

This directory proves that an existing Apache Usergrid SDK works against Losergrid without changes,
and keeps that check repeatable. `check.js` talks to the server only through the SDK's public API.
There is no raw HTTP in it.

## The SDK

| | |
|---|---|
| Package | [`usergrid`](https://www.npmjs.com/package/usergrid) **2.0.0-rc.2** on npm (the Apache Usergrid Node.js SDK, repository `apache/usergrid-nodejs`) |
| Runtime | Node 24 (also works on older Node) |
| Install | `npm install --ignore-scripts`. The SDK and its 58 transitive packages have no install scripts |

Why this one:

- **Node.js SDK**: installs from npm and has a mocha suite that targets a live server.
- Apache's JavaScript SDK (`apache/usergrid-javascript`) is browser-oriented, last pushed in 2017 and not on npm.
- The Java SDK (`apache/usergrid-java`) is not on Maven Central (`org.apache.usergrid:usergrid-java*` returns 404); the repository holds only a prebuilt `usergrid-java-client-2.1.0.jar`.
- The other SDKs (Android, .NET, Python, Swift, `sdks/other`) need other toolchains.

Two quirks of this old SDK, handled here and not in Losergrid:

1. It depends on `url-join: latest`. Since 5.x that package is ESM only and the SDK `require()`s it. `package.json` pins `url-join` 0.0.1 with `overrides` (the version the SDK's tests were written against; later 4.x drops the leading slash in `urljoin("", "a")`).
2. `connect()` and `getConnections()` read the base URL from a `config.json` found under the main script's directory instead of from the client. `check.js` writes that file (git-ignored) from the environment.

## Run it

```sh
docker compose up -d --build                 # from the repository root; superuser password "superuser"
cd sdk-check && npm ci --ignore-scripts
eval "$(./setup.sh)"                         # creates org "sdkcheck" and app "sdkapp" with curl, prints the env vars
npm run check                                # PASS/FAIL per step; exit code 1 on any failure
npm run tutorial                             # chapter 12 of docs/tutorial.md
./run-sdk-tests.sh                           # the SDK's own mocha suite (see below)
```

Environment (set by `setup.sh`, or set them yourself): `LG_URL`, `LG_ORG`, `LG_APP`,
`LG_CLIENT_ID`, `LG_CLIENT_SECRET`. `setup.sh` also reads `LG_SUPERUSER_PASSWORD`, `LG_ORG` and `LG_APP`.

## `check.js`: 25 steps

| Area | Steps (all through the SDK) |
|---|---|
| App auth | `authenticateApp()` (client credentials) |
| Users | guest signup `UsergridUser.create()`; duplicate signup rejected; password login `authenticateUser()`; wrong password rejected; `GET users/me`; admin grants the `admin` role with `usingAuth(appAuth)` |
| Entity CRUD | `POST`; get by uuid; get by name; `save()` (PUT) and read back; `remove()` then 404 |
| Query | `ql` with `where`, `order by`, `limit`; cursor paging with `hasNextPage` and `loadNextPage()`; a `ql` string query |
| Connections | `connect()` by uuid and by name; `getConnections()` OUT and IN; `disconnect()` |
| Assets | multipart upload that creates an entity (`POST`); upload to an existing entity (`PUT`); `downloadAsset()` and a byte compare |
| Logout | `user.logout()` and the revoked token is rejected |

## Results

`check.js` (25 steps):

| | Before the fixes | After |
|---|---|---|
| Passing steps | 2 of 22 run (every guest call got 401 on `/user`; the run then crashed inside the SDK on an error response with an empty body) | **25 of 25** |

The SDK's own suite (`run-sdk-tests.sh`, 196 tests):

| | Before the fixes | After |
|---|---|---|
| Passing | 137 (59 failing, before the fixtures were seeded and before the fixes) | **188** (8 failing, all explained below) |

`run-sdk-tests.sh` creates a fresh app, grants `guest` the sandbox permission `get,post,put,delete:/**` (the suite
assumes it and manipulates it), and seeds what the suite expects to find on the Usergrid sandbox:
the user `authtest` and a collection `nodejs` with 34 entities. It unpacks the SDK into a temporary
directory and installs its dev dependencies there (mocha 5.2, should) with `--ignore-scripts`.
`LG_TRACE=1` prints every HTTP error response.

### What still fails in the SDK suite (8 of 196)

| Test | Cause | Status |
|---|---|---|
| 3 x `authenticateApp()` with bad credentials | Expects Usergrid's `invalid_grant` / "invalid username or password". Losergrid returns the OAuth 2.0 code `invalid_client` (401) | Intentional |
| `usingAuth()` bad token | Expects `auth_bad_access_token`. Losergrid returns `invalid_token` | Intentional (codes are asserted by the TCK and the Admin Portal) |
| `UsergridUser.create()` duplicate username | Expects `duplicate_unique_property_exists` (400). Losergrid returns `entity_unique_property_exists` (409) | Intentional |
| `UsergridResponse` `headers` | Test bug on modern Node: lodash 4.0's `_.assign` no longer copies `IncomingMessage.headers`, so `response.headers` is undefined | SDK / Node issue |
| `UsergridAsset` "init from piped writable stream" | Test bug on modern Node: `fs.writeFile` without a callback throws | SDK / Node issue |

The SDK checks error names only inside its own tests; none of its library code branches on them.

## What was changed in Losergrid to get here

Each change has a test in `losergrid-tck/src/test/java/org/losergrid/tck/UsergridClientCompatTckIT.java`.

| Gap found by the SDK | Fix |
|---|---|
| SDK posts users to `/user`, groups to `/group`, and so on | Singular names of the built-in collections are aliases (`user`, `group`, `role`, `activity`), rewritten before routing and RBAC |
| SDK addresses entities by their `type` (`PUT /dish/{uuid}` for the `dishes` collection) | A path segment that is not a collection but is the singular of one maps to that collection, in the resource and in RBAC path matching |
| `GET /users/me` | Returns the token's user (`path: /users`). Other callers get 404 `service_resource_not_found` |
| `PUT /users/{user}/revoketoken?token=` (logout) | Revokes that token. The token must belong to the user. Action `revoked user token` |
| `PUT /users/{user}/revoketokens` (`logoutAllSessions()`, log out everywhere) | Bumps the user's session version, which ends every access and refresh token issued before. Allowed for the user and for app or org admins. Action `revoked user tokens`. Test: `SessionInvalidationTckIT` |
| Multipart `POST /{collection}` and `PUT /{collection}/{id}` (`file` and `name` parts) | Stored as binary assets, like a raw body `PUT` |
| `POST /{coll}/{id}/{verb}/{uuid}` (target by UUID only) and `DELETE` of the same | Looks the target up in any collection |
| `GET /{coll}/{id}/connections/{verb}` | Alias of `GET /{coll}/{id}/{verb}` |
| Entities listed through a connection | `metadata.path` is the connection path, with `metadata.connecting.{verb}` (outgoing) or `metadata.connections.{verb}` (incoming) links, as Usergrid does |
| `PUT /{coll}/{name}` for a name that does not exist | Creates the entity (SDK `save()` of a new entity) |
| `PUT /{collection}` without an id | Creates the entity; with `ql` it updates the matches (up to `limit`) |
| `DELETE /{collection}?ql=...` | Deletes the matches (up to `limit`). Without `ql` it is refused |
| `ttl` in token requests | Honored in **milliseconds** (as Usergrid), never above the configured maximum |
| `PUT /users/{user}/password` (`oldpassword`, `newpassword`) | Changes the password; app users must give the old one |
| New users have no `activated` flag | New users get `activated: true` |

Already compatible (no change needed): JSON and form-encoded token requests, the `user` object in token
responses, `access_token`/`expires_in`, the `params` echo in list responses (`loadNextPage()` reads it), the
error envelope `{error, error_description}`, cursors and `ql` over every field.

## Notes

- `ql` queries see a write about a second later (Solr is a derived index). `check.js` polls for query results.
  The SDK's tests avoid this because `run-sdk-tests.sh` seeds the data with `?sync=true`.
- Node 24 prints "circular dependency" warnings from the SDK's helpers; run `node --no-warnings check.js` to hide them.
