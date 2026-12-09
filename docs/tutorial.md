# Tutorial: build a restaurant guide with Losergrid

This tutorial builds the backend of a small restaurant guide on Losergrid, step by step, with
`curl`. Losergrid speaks Apache Usergrid's REST API, so everything here also applies to code
written for Usergrid, and chapter 12 does the same with the Usergrid Node.js SDK.

You will:

- run Losergrid on your machine;
- create an organization, an admin and an application;
- let app users sign up and log in;
- store restaurants as JSON entities and query them with `ql`;
- connect users to restaurants they like;
- control who can do what with roles and permissions;
- attach photos, post activities to feeds and count events.

It takes about 30 minutes. Each step builds on the one before, so run them in order in one shell.

> The build runs every shell block in this file against a real server (`TutorialTckIT` in
> `losergrid-tck`), so the commands and outputs shown here are tested.

## 0. Prerequisites

- Docker (for the server)
- `curl` and [`jq`](https://jqlang.org/) (for the commands)
- Node 24 and npm, only for chapter 12

## 1. Start Losergrid

From the repository root:

<!-- tutorial:skip -->
```sh
docker compose up --build -d
```

This starts Cassandra (the database), Solr (the search index), NATS (the event stream), RustFS
(file storage) and the Losergrid API on port 8080. The first build takes a few minutes. The API
is ready when this prints `UP`:

<!-- tutorial:skip -->
```sh
curl -s localhost:8080/q/health/ready | jq -r .status
```

Now set the variables the rest of the tutorial uses. Change them if you run the tutorial a second
time against the same server, because organization and user names must be unique.

```sh
export LG=${LG:-http://localhost:8080}       # the Losergrid server
export ORG=${ORG:-acme}                      # your organization
export APP=${APP:-eats}                      # your application
export ADMIN=${ADMIN:-ada}                   # the organization's admin user
export SUPERUSER_PASSWORD=${SUPERUSER_PASSWORD:-superuser}
CT='Content-Type: application/json'
```

## 2. An organization, an admin and an application

Losergrid has two kinds of accounts:

- **Admin users** manage organizations and applications through `/management`.
- **App users** belong to one application and live in its `/users` collection.

An **organization** owns **applications**. All app data lives under `/{org}/{app}/`.

Log in as the system administrator `superuser` (created by `docker compose`). Every login returns
an OAuth 2.0 bearer token:

```sh
SU=$(curl -s "$LG/management/token" -H "$CT" \
  -d "{\"grant_type\":\"password\",\"username\":\"superuser\",\"password\":\"$SUPERUSER_PASSWORD\"}" \
  | jq -r .access_token)
```

Create the organization together with its first admin:

```sh
curl -s "$LG/management/organizations" -H "$CT" -H "Authorization: Bearer $SU" \
  -d "{\"organization\":\"$ORG\",\"username\":\"$ADMIN\",\"password\":\"$ADMIN-password\"}" | jq .status
```

```
"ok"
```

From now on, work as that admin. Log in, and create the application:

```sh
ADMIN_TOKEN=$(curl -s "$LG/management/token" -H "$CT" \
  -d "{\"grant_type\":\"password\",\"username\":\"$ADMIN\",\"password\":\"$ADMIN-password\"}" \
  | jq -r .access_token)
curl -s "$LG/management/orgs/$ORG/apps" -H "$CT" -H "Authorization: Bearer $ADMIN_TOKEN" \
  -d "{\"name\":\"$APP\"}" | jq .status
```

A server-side program should not log in as a person. Give it **client credentials** for the
application instead. The secret is shown only once:

```sh
CREDS=$(curl -s -X POST "$LG/management/orgs/$ORG/apps/$APP/credentials" \
  -H "Authorization: Bearer $ADMIN_TOKEN")
CLIENT_ID=$(echo "$CREDS" | jq -r .data.credentials.client_id)
CLIENT_SECRET=$(echo "$CREDS" | jq -r .data.credentials.client_secret)
```

The program exchanges them for a token at the application's own token endpoint. An app client
token has full access to that application, and to nothing else:

```sh
A="$LG/$ORG/$APP"                            # the application's base URL
APP_TOKEN=$(curl -s "$A/token" -H "$CT" \
  -d "{\"grant_type\":\"client_credentials\",\"client_id\":\"$CLIENT_ID\",\"client_secret\":\"$CLIENT_SECRET\"}" \
  | jq -r .access_token)
```

## 3. App users: sign up and log in

Anyone may create an account, because the built-in `guest` role allows `POST /users` without a
token (chapter 7 explains roles):

```sh
curl -s "$A/users" -H "$CT" \
  -d '{"username":"dave","name":"Dave","email":"dave@example.com","password":"dave-password"}' \
  | jq '.entities[0] | {type, username, activated}'
```

```json
{
  "type": "user",
  "username": "dave",
  "activated": true
}
```

The password is stored as an Argon2id hash, outside the entity: it never appears in a response.
Create a second user, `ana`, the same way:

```sh
curl -s "$A/users" -H "$CT" \
  -d '{"username":"ana","name":"Ana","email":"ana@example.com","password":"ana-password"}' > /dev/null
```

App users log in at the application's token endpoint with the `password` grant:

```sh
LOGIN=$(curl -s "$A/token" -H "$CT" \
  -d '{"grant_type":"password","username":"dave","password":"dave-password"}')
DAVE=$(echo "$LOGIN" | jq -r .access_token)
DAVE_REFRESH=$(echo "$LOGIN" | jq -r .refresh_token)
echo "$LOGIN" | jq '{token_type, expires_in}'
```

```json
{
  "token_type": "Bearer",
  "expires_in": 3600
}
```

`GET /users/me` returns the user behind a token:

```sh
curl -s "$A/users/me" -H "Authorization: Bearer $DAVE" | jq -r '.entities[0].username'
```

```
dave
```

The access token expires after an hour. Exchange the refresh token for a new pair (each refresh
token works once), and revoke a token to log out:

```sh
LOGIN=$(curl -s "$A/token" -H "$CT" \
  -d "{\"grant_type\":\"refresh_token\",\"refresh_token\":\"$DAVE_REFRESH\"}")
OLD=$DAVE
DAVE=$(echo "$LOGIN" | jq -r .access_token)
curl -s "$A/token/revoke" -H "$CT" -d "{\"token\":\"$OLD\"}" > /dev/null
curl -s -o /dev/null -w '%{http_code}\n' "$A/users/me" -H "Authorization: Bearer $OLD"
```

```
401
```

Log Ana in too; later chapters need her token:

```sh
ANA=$(curl -s "$A/token" -H "$CT" \
  -d '{"grant_type":"password","username":"ana","password":"ana-password"}' | jq -r .access_token)
```

## 4. Entities

Everything in an application is an **entity**: a JSON object in a **collection**. You do not
declare collections or schemas; posting to `/restaurants` creates the collection.

```sh
curl -s -X POST "$A/restaurants" -H "$CT" -H "Authorization: Bearer $APP_TOKEN" \
  -d '{"name":"ThaiVilla","cuisine":"thai","rating":4.8,"open":true,
       "address":{"city":"Raleigh"},"location":{"latitude":35.7796,"longitude":-78.6382}}' | jq .
```

```json
{
  "action": "post",
  "application": "…",
  "path": "/restaurants",
  "entities": [
    {
      "uuid": "…",
      "type": "restaurant",
      "created": 1796760000000,
      "modified": 1796760000000,
      "name": "ThaiVilla",
      "cuisine": "thai",
      …
      "metadata": { "path": "/restaurants/…" }
    }
  ],
  "timestamp": 1796760000000,
  "duration": 12,
  "count": 1
}
```

Every response has this **envelope**. The entity gets a `uuid`, a `type` (the singular of the
collection name), and `created` and `modified` times.

Post an array to create several at once:

```sh
curl -s -X POST "$A/restaurants?sync=true" -H "$CT" -H "Authorization: Bearer $APP_TOKEN" -d '[
  {"name":"ThaiExpress","cuisine":"thai","rating":4.2,"open":false,"tags":["lunch"],
   "address":{"city":"Cary"},"location":{"latitude":35.7915,"longitude":-78.7811}},
  {"name":"BellaNapoli","cuisine":"italian","rating":4.9,"open":true,"tags":["pizza"],
   "description":"Wood-fired pizza","address":{"city":"Durham"},
   "location":{"latitude":35.9940,"longitude":-78.8986}},
  {"name":"Noodle Bar","cuisine":"thai","rating":3.9,"open":true,
   "description":"Spicy noodles and curries","address":{"city":"Raleigh"},
   "location":{"latitude":35.7801,"longitude":-78.6390}}
]' | jq .count
```

```
3
```

About `?sync=true`: Cassandra stores the entity at once, but the search index that `ql` uses is
updated a moment later, in the background. `sync=true` waits for the index, so the queries in the
next chapter see the new restaurants. Normal clients leave it off.

Read an entity by `uuid`, or by `name` (for users, by `username` or `email`). Names are unique
within a collection and not case sensitive:

```sh
THAI=$(curl -s "$A/restaurants/thaivilla" -H "Authorization: Bearer $APP_TOKEN" | jq -r '.entities[0].uuid')
curl -s "$A/restaurants/$THAI" -H "Authorization: Bearer $APP_TOKEN" | jq -r '.entities[0].name'
```

```
ThaiVilla
```

`PUT` merges the fields you send into the entity. Send `null` to remove a field:

```sh
curl -s -X PUT "$A/restaurants/thaivilla?sync=true" -H "$CT" -H "Authorization: Bearer $APP_TOKEN" \
  -d '{"rating":4.9,"open":null}' | jq '.entities[0] | {name, rating, open}'
```

```json
{
  "name": "ThaiVilla",
  "rating": 4.9,
  "open": null
}
```

A second restaurant with the same name is refused:

```sh
STATUS=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$A/restaurants" -H "$CT" \
  -H "Authorization: Bearer $APP_TOKEN" -d '{"name":"THAIVILLA"}')
echo "$STATUS"; test "$STATUS" = 409
```

```
409
```

Create one to delete, and delete it:

```sh
curl -s -X POST "$A/restaurants" -H "$CT" -H "Authorization: Bearer $APP_TOKEN" -d '{"name":"Closed Diner"}' > /dev/null
curl -s -X DELETE "$A/restaurants/closed%20diner" -H "Authorization: Bearer $APP_TOKEN" | jq -r .action
```

```
delete
```

## 5. Querying with `ql`

`ql` is Usergrid's SQL-like query language. Pass it in the `ql` query parameter; `curl -G
--data-urlencode` does the encoding:

```sh
q() { curl -s -G "$A/restaurants" -H "Authorization: Bearer $APP_TOKEN" --data-urlencode "ql=$1" \
        | jq -c '[.entities[].name]'; }
q "select * where cuisine = 'thai' order by rating desc"
```

```
["ThaiVilla","ThaiExpress","Noodle Bar"]
```

Conditions combine with `and`, `or` and `not`. Nested fields use dots. Text matching is not case
sensitive:

```sh
q "cuisine = 'thai' and address.city = 'raleigh' order by name"
q "not cuisine = 'thai'"
```

```
["Noodle Bar","ThaiVilla"]
["BellaNapoli"]
```

`contains` searches words in text, with `*` as a wildcard. Arrays match if any element matches:

```sh
q "description contains 'noodles'"
q "name contains 'thai*' order by name"
q "tags = 'pizza'"
```

```
["Noodle Bar"]
["ThaiExpress","ThaiVilla"]
["BellaNapoli"]
```

`within` finds entities with a `location` near a point (distance in meters):

```sh
q "location within 2000 of 35.78, -78.64 order by name"
```

```
["Noodle Bar","ThaiVilla"]
```

### Paging with cursors

`limit` sets the page size (default 10, maximum 1000). When there are more results, the response
has a `cursor`; pass it back to get the next page:

```sh
PAGE=$(curl -s -G "$A/restaurants" -H "Authorization: Bearer $APP_TOKEN" \
  --data-urlencode "ql=select * order by name" --data-urlencode "limit=2")
echo "$PAGE" | jq -c '[.entities[].name]'
CURSOR=$(echo "$PAGE" | jq -r .cursor)
curl -s -G "$A/restaurants" -H "Authorization: Bearer $APP_TOKEN" \
  --data-urlencode "ql=select * order by name" --data-urlencode "limit=2" \
  --data-urlencode "cursor=$CURSOR" | jq -c '[.entities[].name]'
```

```
["BellaNapoli","Noodle Bar"]
["ThaiExpress","ThaiVilla"]
```

A syntax error returns `400` with the error `ql_syntax_error`.

## 6. Connections

Entities link to each other with **connections**: named, directed edges such as
`dave likes ThaiVilla`. The URL reads like the sentence:

```sh
curl -s -X POST "$A/users/dave/likes/restaurants/thaivilla" -H "Authorization: Bearer $APP_TOKEN" > /dev/null
curl -s -X POST "$A/users/dave/likes/restaurants/bellanapoli" -H "Authorization: Bearer $APP_TOKEN" > /dev/null
curl -s "$A/users/dave/likes" -H "Authorization: Bearer $APP_TOKEN" | jq -c '[.entities[].name]'
```

```
["BellaNapoli","ThaiVilla"]
```

Go the other way with `connecting`: who likes ThaiVilla?

```sh
curl -s "$A/restaurants/thaivilla/connecting/likes" -H "Authorization: Bearer $APP_TOKEN" \
  | jq -c '[.entities[].username]'
```

```
["dave"]
```

A single entity lists its connections in `metadata`:

```sh
curl -s "$A/users/dave" -H "Authorization: Bearer $APP_TOKEN" | jq -c '.entities[0].metadata.connections | keys'
```

```
["likes"]
```

`ql` works over a connection too. Connections reach the search index in the background, a moment
after you create them (there is no `sync=true` for them), so this helper repeats a command until it
returns something other than `[]`, for up to 15 seconds:

```sh
until_found() { for i in $(seq 15); do out=$("$@"); [ "$out" != "[]" ] && break; sleep 1; done; echo "$out"; }
liked_over() { curl -s -G "$A/users/dave/likes" -H "Authorization: Bearer $APP_TOKEN" \
                 --data-urlencode "ql=rating > $1" | jq -c '[.entities[].name]'; }
until_found liked_over 4.85
```

```
["BellaNapoli","ThaiVilla"]
```

`DELETE` on the same URL removes a connection. Deleting an entity removes its connections.

## 7. Roles and permissions

So far you used the app token, which can do anything. App users are limited by **roles**. A role
is a list of **permissions** of the form `operations:path`. Paths are relative to the app and may
use `*` (one segment), `**` (any depth) and `${user}` (the caller).

Every application starts with three roles:

| Role | Applies to | Permissions |
|---|---|---|
| `guest` | every request, even without a token | `post:/users` |
| `default` | every logged-in app user | `get:/**`, `get,post,put,delete:/users/${user}/**` |
| `admin` | users you give it | `get,post,put,delete:/**` |

So Dave can read everything and change only his own user. Writing a review fails:

```sh
STATUS=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$A/reviews" -H "$CT" \
  -H "Authorization: Bearer $DAVE" -d '{"title":"Great curry","stars":5}')
echo "$STATUS"; test "$STATUS" = 403
```

```
403
```

Create a `critic` role that may write reviews, and give it to Dave:

```sh
curl -s -X POST "$A/roles" -H "$CT" -H "Authorization: Bearer $APP_TOKEN" \
  -d '{"name":"critic","title":"Critic"}' > /dev/null
curl -s -X POST "$A/roles/critic/permissions" -H "$CT" -H "Authorization: Bearer $APP_TOKEN" \
  -d '{"permission":"post,put:/reviews/**"}' | jq -c .data
curl -s -X POST "$A/users/dave/roles/critic" -H "Authorization: Bearer $APP_TOKEN" > /dev/null
```

```
["post,put:/reviews/**"]
```

Now the same request works:

```sh
curl -s -X POST "$A/reviews" -H "$CT" -H "Authorization: Bearer $DAVE" \
  -d '{"title":"Great curry","stars":5}' | jq -r '.entities[0].type'
```

```
review
```

Things to know:

- Roles can also be given to a group (`POST /groups/{group}/roles/{role}`); every member of the
  group gets them. Permissions can be given to one user at `/users/{user}/permissions`.
- Only org admins, client credentials and app users with the `admin` role can change roles,
  permissions or group membership. That is why Dave cannot give himself a role through
  `/users/dave/roles`, although `default` lets him change `/users/dave/**`.
- Ana is not a critic, so she still gets `403` from `POST /reviews`.

## 8. Assets: photos and files

Any entity can carry one binary file. `PUT` it with its real content type (anything but JSON):

```sh
printf 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==' \
  | base64 -d > photo.png
curl -s -X PUT "$A/restaurants/thaivilla" -H "Authorization: Bearer $APP_TOKEN" \
  -H 'Content-Type: image/png' --data-binary @photo.png | jq '.entities[0]["file-metadata"]'
```

```json
{
  "content-type": "image/png",
  "content-length": 70,
  "checksum": "…",
  "etag": "…",
  "last-modified": …
}
```

The file goes to S3-compatible storage (RustFS here); the entity records its `file-metadata`.
Download it by asking for that content type, or with `?download=true`:

```sh
curl -s "$A/restaurants/thaivilla" -H "Authorization: Bearer $APP_TOKEN" -H 'Accept: image/png' -o copy.png
cmp photo.png copy.png && echo same
rm -f photo.png copy.png
```

```
same
```

## 9. Activities and feeds

An **activity** is a short post such as "Ana reviewed ThaiVilla". A user's **feed** shows their own
activities and those of everyone they follow. Following is a connection with the verb
`following`. Dave follows Ana (his own `/users/dave/**` permission allows it):

```sh
curl -s -X POST "$A/users/dave/following/users/ana" -H "Authorization: Bearer $DAVE" > /dev/null
```

Ana posts an activity. `verb` is required; `actor` and `published` are filled in for her:

```sh
curl -s -X POST "$A/users/ana/activities" -H "$CT" -H "Authorization: Bearer $ANA" \
  -d '{"verb":"post","content":"Best pad thai in town at ThaiVilla"}' \
  | jq '.entities[0] | {type, verb, actor: .actor.displayName}'
```

```json
{
  "type": "activity",
  "verb": "post",
  "actor": "Ana"
}
```

The activity reaches followers' feeds in the background, normally within a second, so use the
`until_found` helper from chapter 6:

```sh
daves_feed() { curl -s "$A/users/dave/feed" -H "Authorization: Bearer $DAVE" | jq -c '[.entities[].content]'; }
until_found daves_feed
```

```
["Best pad thai in town at ThaiVilla"]
```

Groups work the same way: `POST /groups/{group}/activities` reaches every member's feed.

## 10. Counters

Counters count things over time, such as page views. Send an **event** with the counters to add
to:

```sh
curl -s -X POST "$A/events" -H "$CT" -H "Authorization: Bearer $APP_TOKEN" \
  -d '{"counters":{"restaurant.views":3,"restaurant.searches":1}}' > /dev/null
curl -s -X POST "$A/events" -H "$CT" -H "Authorization: Bearer $APP_TOKEN" \
  -d '{"counters":{"restaurant.views":2}}' > /dev/null
curl -s -G "$A/counters" -H "Authorization: Bearer $APP_TOKEN" \
  --data-urlencode "counter=restaurant.views" | jq -c '.counters[0] | {name, total: .values[0].value}'
```

```
{"name":"restaurant.views","total":5}
```

Add `resolution=minute|hour|day|month` with `start_time` and `end_time` (epoch milliseconds) to get
one value per time bucket. `GET /counters` without a `counter` lists the counter names.

## 11. The Admin Portal

Everything above is also in the browser at <http://localhost:8080/portal>. Log in as your admin
(`ada` / `ada-password`) and pick the `eats` application:

| Portal page | What you did in this tutorial |
|---|---|
| Org Administration | the organization, its admins, client credentials |
| App Overview | the collections and their sizes, app credentials, re-index |
| Users | Dave and Ana; their Graph tab shows the `likes` and `following` connections |
| Roles | `critic` and its permissions grid |
| Data | the restaurants; run any `ql` query; edit an entity and its photo |
| Activities | Ana's post |
| Shell | type `get /restaurants?ql=select * where cuisine='thai'` |

## 12. The same with the Usergrid Node.js SDK

Code written for Apache Usergrid works against Losergrid. This is the Apache Usergrid Node.js SDK
(npm `usergrid` 2.0.0-rc.2), unchanged. This is an excerpt of
[`sdk-check/tutorial.js`](../sdk-check/tutorial.js), which runs as is (`call` there turns the SDK's
callbacks into promises, and it uses fresh names so it can run more than once):

```js
const UsergridClient = require('usergrid/lib/client')
const UsergridQuery = require('usergrid/lib/query')
const UsergridUser = require('usergrid/lib/user')
const UsergridAuth = require('usergrid/lib/auth')

// Client credentials give an app token; authMode APP makes the SDK send it.
const client = new UsergridClient({ baseUrl, orgId, appId, clientId, clientSecret,
    authMode: UsergridAuth.AUTH_MODE_APP })
await call(cb => client.authenticateApp({ clientId, clientSecret }, cb))

await call(cb => client.POST({ type: 'restaurants', name: 'pho-king', cuisine: 'vietnamese', rating: 4.5 }, cb))
const thai = await call(cb => client.GET(
    new UsergridQuery('restaurants').fromString("select * where cuisine = 'thai' order by rating desc"), cb))
console.log(thai.response.entities.map(e => e.name))

// An app user signs up, logs in and likes a restaurant.
await call(cb => new UsergridUser({ username: 'dave', password: 'dave-password' }).create(client, cb))
await call(cb => client.authenticateUser({ username: 'dave', password: 'dave-password' }, cb))
client.authMode = UsergridAuth.AUTH_MODE_USER
await call(cb => client.connect('users', 'dave', 'likes', 'restaurants', 'pho-king', cb))
await call(cb => client.currentUser.logout(client, cb))
```

Run it against your server (`setup.sh` creates an org `sdkcheck` and an app `sdkapp` for it):

<!-- tutorial:skip -->
```sh
cd sdk-check && npm ci --ignore-scripts && eval "$(./setup.sh)" && npm run tutorial
```

[`sdk-check/README.md`](../sdk-check/README.md) lists what the SDK check covers and the SDK tests
that still fail.

## 13. Differences from Apache Usergrid, and next steps

Losergrid follows Usergrid's REST API, with these known differences:

- Error codes follow OAuth 2.0 where Usergrid did not: bad client credentials give
  `invalid_client` (Usergrid: `invalid_grant`), a bad token gives `invalid_token` (Usergrid:
  `auth_bad_access_token`), and a duplicate name gives `409 entity_unique_property_exists`
  (Usergrid: `400 duplicate_unique_property_exists`).
- `POST /events` updates counters but does not store an `event` entity.
- `PUT /users/{user}/revoketokens` (log out everywhere) is not implemented yet.
- Push notifications are not part of Losergrid.

Next:

- [README](../README.md): reference for authentication, assets, activities, counters and
  observability (metrics, traces and a Grafana dashboard).
- [`losergrid-tck`](../losergrid-tck/README.md): the compatibility tests, a precise description of
  every endpoint's behavior.
- [Architecture and internals guide](https://losergrid.org/docs/internals/): how Losergrid is
  built on Cassandra, Solr and NATS.

To start over, `docker compose down -v` deletes all data.
