# losergrid-tck

A black-box Usergrid REST API compatibility suite. It talks to the server only over HTTP, so it can
run against Losergrid or any other Usergrid-compatible server.

## Run it

`./mvnw verify` runs it after `losergrid-api` is packaged. The suite then:

1. Starts Cassandra 5, OpenSearch 2 (default; pass `-Psolr-tck` for SolrCloud 9 with the Losergrid
   configset), NATS JetStream and RustFS with Testcontainers.
2. Launches `losergrid-api/target/quarkus-app/quarkus-run.jar` with its production config
   (auth enabled), pointed at those containers. Server output goes to `target/tck-server.log`.
3. Runs every `*TckIT` class against it, then stops everything.

To run only the TCK: `./mvnw -pl losergrid-tck -am verify` (OpenSearch) or
`./mvnw -Psolr-tck -pl losergrid-tck -am verify` (Solr 9).

To target a server that is already running:

```sh
./mvnw -pl losergrid-tck verify \
  -Dlosergrid.tck.base-url=http://localhost:8080 \
  -Dlosergrid.tck.superuser=superuser \
  -Dlosergrid.tck.superuser-password=superuser
```

The server needs a system administrator, because every suite creates its own organization.

## Coverage

| Suite | Contract |
|---|---|
| `ManagementTckIT` | `/status`, organizations, applications, org admins, `/management/token` grants, org client credentials |
| `EntityCrudTckIT` | Response envelope, CRUD by UUID and name, PUT merge, unique keys, batch POST, cursor paging |
| `GraphTckIT` | Connections, `/connecting`, disconnect, cascade cleanup on delete |
| `QueryTckIT` | Async search indexing, `ql` operators, full text, geo, sort, cursors, `ql` over connections |
| `AuthRbacTckIT` | Built-in roles, `guest` enforcement, `/users/${user}` isolation, no self-escalation, groups, per-user grants, app clients, refresh and revoke |
| `SessionInvalidationTckIT` | Old access and refresh tokens fail after an admin password change or reset, an app-user password change (endpoint and entity update), user deletion and `revoketokens`; a fresh login works |
| `AssetTckIT` | Binary PUT/GET round trip through S3 with `file-metadata` |
| `TutorialTckIT` | Runs every shell step of [`docs/tutorial.md`](../docs/tutorial.md) (needs `bash`, `curl` and `jq`; skipped without them) |
