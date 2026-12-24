# Agent guide for Losergrid

Read [README.md](README.md) and the [architecture and internals guide](https://losergrid.org/docs/internals/) before making changes.

## Build and test

- `./mvnw verify` builds every module and runs the unit tests, the Testcontainers integration tests (including the shared search contract suite against both OpenSearch and Solr), and the TCK (`losergrid-tck`, OpenSearch default). Use `./mvnw -Psolr-tck -pl losergrid-tck verify` to run the full TCK against Solr 9. It needs Docker and must pass before you commit.
- `losergrid-api` builds the Admin Portal (`losergrid-ui`, React + Vite) with Quarkus Quinoa, which runs `npm ci`, `npm test` and `npm run build`, so the build needs Node 24. The API ITs set `quarkus.quinoa.enabled=false`. Portal code conventions are in `losergrid-ui/README.md`.
- `portal` is a reserved org name: `PortalRoutes` sends browser page loads under `/portal/` to the portal before the REST layer sees them.
- `./mvnw test` runs only the unit tests (no Docker).
- `./mvnw -pl <module> -am test` builds and tests a single module.
- Dev stack: `docker compose up -d cassandra opensearch nats rustfs rustfs-init` (plain `docker compose up` also starts the `api` container, built from `docker/Dockerfile`; add `-f docker-compose.solr.yml` for Apache Solr 9). Run the API with `./mvnw -pl losergrid-api -am quarkus:dev`.

## Rules

- Cassandra is the only source of truth. The search index (OpenSearch default, Solr optional) is derived and must be rebuildable from Cassandra.
- Use pure CQL through the Apache Cassandra Java Driver 4.x. Don't add Thrift, a custom MVCC layer, or property shredding.
- Dynamic search field suffixes are defined in `IndexFieldType` (losergrid-core) and must stay in sync with `OpenSearchIndexInitializer` (`losergrid-search-opensearch`) and `solr/configset/losergrid/conf/managed-schema.xml`.
- Every CQL schema change goes in a new `losergrid-storage-cql/src/main/resources/cql/V00N__*.cql` file. Never edit a script that has already shipped.
- Keep the Usergrid REST response envelope and semantics compatible. Use the TCK to prove it.
- Version numbers live in the parent `pom.xml`. Before adding a dependency, check whether the Quarkus BOM already manages it.
- Java package root: `org.losergrid`.
- Every REST resource method declares who may call it with `@Access` (`org.losergrid.api.auth`). A method without it is restricted to the system administrator.
- `losergrid-api/src/test/resources/application.properties` turns auth off for the Phase 1–4 tests. Tests of auth behavior use `AuthTestProfile`; the TCK runs the packaged server with auth on.
