package org.losergrid.storage.cql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.config.DefaultDriverOption;
import com.datastax.oss.driver.api.core.config.DriverConfigLoader;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.exception.ConflictException;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.model.Application;
import org.losergrid.core.model.Entity;
import org.losergrid.core.model.GraphEdge;
import org.losergrid.core.model.Organization;
import org.losergrid.core.model.Page;
import org.testcontainers.cassandra.CassandraContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class CqlStorageIT {

    private static final String KEYSPACE = "losergrid_storage_it";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Container
    static final CassandraContainer cassandra = new CassandraContainer("cassandra:5.0")
            .withEnv("MAX_HEAP_SIZE", "512M")
            .withEnv("HEAP_NEWSIZE", "128M")
            .withStartupTimeout(Duration.ofMinutes(3));

    private static CqlSession session;
    private static TenantRepository tenants;
    private static EntityRepository entities;
    private static GraphRepository graph;
    private static CounterRepository counters;

    @BeforeAll
    static void setUp() {
        DriverConfigLoader loader = DriverConfigLoader.programmaticBuilder()
                .withDuration(DefaultDriverOption.REQUEST_TIMEOUT, Duration.ofSeconds(10))
                .withDuration(DefaultDriverOption.CONNECTION_INIT_QUERY_TIMEOUT, Duration.ofSeconds(10))
                .withDuration(DefaultDriverOption.METADATA_SCHEMA_REQUEST_TIMEOUT, Duration.ofSeconds(10))
                .build();

        session = CqlSession.builder()
                .withConfigLoader(loader)
                .addContactPoint(cassandra.getContactPoint())
                .withLocalDatacenter(cassandra.getLocalDatacenter())
                .build();

        SchemaMigrator migrator = new SchemaMigrator(session);
        String replication = "{'class': 'SimpleStrategy', 'replication_factor': 1}";
        migrator.migrate(KEYSPACE, replication);
        // Verify migrations are idempotent.
        migrator.migrate(KEYSPACE, replication);

        tenants = new TenantRepository(session, KEYSPACE);
        entities = new EntityRepository(session, KEYSPACE, MAPPER);
        graph = new GraphRepository(session, KEYSPACE, entities);
        counters = new CounterRepository(session, KEYSPACE);
    }

    @AfterAll
    static void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    void tenantLifecycleEnforcesUniquenessAndMissingOrg() {
        Organization org = tenants.createOrganization("AcmeOrg");
        assertThat(org.name()).isEqualTo("acmeorg");

        assertThatThrownBy(() -> tenants.createOrganization("acmeorg"))
                .isInstanceOf(ConflictException.class);

        assertThat(tenants.listOrganizations())
                .extracting(Organization::name)
                .contains("acmeorg");

        assertThatThrownBy(() -> tenants.createApplication("missingorg", "app1"))
                .isInstanceOf(NotFoundException.class);

        Application app = tenants.createApplication("acmeorg", "Sandbox");
        assertThat(app.orgName()).isEqualTo("acmeorg");
        assertThat(app.name()).isEqualTo("sandbox");

        assertThatThrownBy(() -> tenants.createApplication("acmeorg", "sandbox"))
                .isInstanceOf(ConflictException.class);

        assertThat(tenants.listApplications("acmeorg"))
                .extracting(Application::name)
                .containsExactly("sandbox");
    }

    @Test
    void entityCrudUniqueKeysAndCursorPagination() {
        Application app = tenants.createApplication(
                tenants.createOrganization("crudorg").name(),
                "shop");

        ObjectNode r1 = MAPPER.createObjectNode();
        r1.put("name", "ThaiVilla");
        r1.put("cuisine", "thai");
        Entity created = entities.create(app.id(), "restaurants", r1);
        assertThat(created.type()).isEqualTo("restaurant");
        assertThat(created.version()).isEqualTo(1L);

        assertThat(entities.findById(app.id(), "restaurants", created.uuid())).isPresent();
        assertThat(entities.findByIdOrName(app.id(), "restaurants", "THAIVILLA"))
                .get()
                .extracting(Entity::uuid)
                .isEqualTo(created.uuid());

        ObjectNode dup = MAPPER.createObjectNode().put("name", "thaivilla");
        assertThatThrownBy(() -> entities.create(app.id(), "restaurants", dup))
                .isInstanceOf(ConflictException.class);

        ObjectNode rename = MAPPER.createObjectNode()
                .put("name", "BangkokKitchen")
                .put("rating", 4.9);
        Entity updated = entities.update(app.id(), "restaurants", "thaivilla", rename);
        assertThat(updated.version()).isEqualTo(2L);
        assertThat(updated.properties().get("cuisine").asText()).isEqualTo("thai");
        assertThat(entities.findByIdOrName(app.id(), "restaurants", "thaivilla")).isEmpty();
        assertThat(entities.findByIdOrName(app.id(), "restaurants", "bangkokkitchen")).isPresent();

        // Old unique name is freed after rename.
        Entity reused = entities.create(app.id(), "restaurants",
                MAPPER.createObjectNode().put("name", "thaivilla"));
        assertThat(reused.uuid()).isNotEqualTo(created.uuid());

        entities.delete(app.id(), "restaurants", reused.uuid().toString());
        assertThat(entities.findById(app.id(), "restaurants", reused.uuid())).isEmpty();
        assertThat(entities.findByIdOrName(app.id(), "restaurants", "thaivilla")).isEmpty();

        // Clean up renamed entity before testing pagination count cleanly in a separate collection.
        Set<UUID> inserted = new HashSet<>();
        for (int i = 0; i < 30; i++) {
            Entity item = entities.create(app.id(), "items",
                    MAPPER.createObjectNode().put("name", "item-" + i).put("seq", i));
            inserted.add(item.uuid());
        }

        Set<UUID> scanned = new HashSet<>();
        String cursor = null;
        int pages = 0;
        do {
            Page<Entity> page = entities.listCollection(app.id(), "items", 7, cursor);
            assertThat(page.items()).hasSizeLessThanOrEqualTo(7);
            page.items().forEach(e -> scanned.add(e.uuid()));
            cursor = page.cursor();
            pages++;
            assertThat(pages).isLessThanOrEqualTo(20);
        } while (cursor != null);

        assertThat(scanned).containsExactlyInAnyOrderElementsOf(inserted);

        // Bounded member counts.
        assertThat(entities.countMembers(app.id(), "items", 1000))
                .isEqualTo(new EntityRepository.MemberCount(inserted.size(), false));
        assertThat(entities.countMembers(app.id(), "items", 5))
                .isEqualTo(new EntityRepository.MemberCount(5, true));
        assertThat(entities.countMembers(app.id(), "items", inserted.size()))
                .isEqualTo(new EntityRepository.MemberCount(inserted.size(), false));
        assertThat(entities.countMembers(app.id(), "nothing", 10))
                .isEqualTo(new EntityRepository.MemberCount(0, false));
    }

    @Test
    void graphConnectionsTraversalIdempotencyAndCascadeCleanup() {
        Application app = tenants.createApplication(
                tenants.createOrganization("graphorg").name(),
                "social");

        Entity dave = entities.create(app.id(), "users",
                MAPPER.createObjectNode().put("username", "dave").put("email", "dave@example.com"));
        Entity alex = entities.create(app.id(), "users",
                MAPPER.createObjectNode().put("username", "alex").put("email", "alex@example.com"));
        Entity post = entities.create(app.id(), "posts",
                MAPPER.createObjectNode().put("name", "post-1").put("title", "Hello"));

        // Idempotent connect: connecting twice preserves the original createdId and yields 1 edge.
        GraphEdge first = graph.connect(app.id(), dave, "following", alex);
        GraphEdge second = graph.connect(app.id(), dave, "following", alex);
        assertThat(second.createdId()).isEqualTo(first.createdId());
        assertThat(graph.listOutgoing(app.id(), dave.uuid(), "following", 10, null).items())
                .extracting(Entity::uuid)
                .containsExactly(alex.uuid());
        assertThat(graph.listIncoming(app.id(), alex.uuid(), "following", 10, null).items())
                .extracting(Entity::uuid)
                .containsExactly(dave.uuid());

        // Distinct verbs: only verbs with live edges are reported, bounded by the cap.
        graph.connect(app.id(), dave, "likes", post);
        GraphRepository.EdgeVerbs daveVerbs = graph.listEdgeVerbs(app.id(), dave.uuid(), 100);
        assertThat(daveVerbs.outgoing()).containsExactlyInAnyOrder("following", "likes");
        assertThat(daveVerbs.incoming()).isEmpty();
        assertThat(graph.listEdgeVerbs(app.id(), alex.uuid(), 100).incoming()).containsExactly("following");
        assertThat(graph.listEdgeVerbs(app.id(), dave.uuid(), 1).outgoing()).hasSize(1);
        assertThat(graph.disconnect(app.id(), dave, "likes", post)).isTrue();
        assertThat(graph.listEdgeVerbs(app.id(), dave.uuid(), 100).outgoing()).containsExactly("following");
        assertThat(graph.listEdgeVerbs(app.id(), post.uuid(), 100).incoming()).isEmpty();

        // Idempotent disconnect: first true, second false.
        assertThat(graph.disconnect(app.id(), dave, "following", alex)).isTrue();
        assertThat(graph.disconnect(app.id(), dave, "following", alex)).isFalse();
        assertThat(graph.listOutgoing(app.id(), dave.uuid(), "following", 10, null).items()).isEmpty();
        assertThat(graph.listIncoming(app.id(), alex.uuid(), "following", 10, null).items()).isEmpty();
        assertThat(graph.listEdgeVerbs(app.id(), dave.uuid(), 100).outgoing()).isEmpty();
        assertThat(graph.listEdgeVerbs(app.id(), alex.uuid(), 100).incoming()).isEmpty();

        // Exact-multiple cursor pagination: 14 targets with limit=7 -> 2 pages, final cursor == null.
        List<Entity> fourteen = new ArrayList<>();
        for (int i = 0; i < 14; i++) {
            Entity u = entities.create(app.id(), "users",
                    MAPPER.createObjectNode().put("username", "u14-" + i).put("email", "u14-" + i + "@ex.com"));
            fourteen.add(u);
            graph.connect(app.id(), dave, "follows14", u);
        }
        Page<Entity> p1 = graph.listOutgoing(app.id(), dave.uuid(), "follows14", 7, null);
        assertThat(p1.items()).hasSize(7);
        assertThat(p1.cursor()).isNotNull();
        Page<Entity> p2 = graph.listOutgoing(app.id(), dave.uuid(), "follows14", 7, p1.cursor());
        assertThat(p2.items()).hasSize(7);
        assertThat(p2.cursor()).isNull();
        Set<UUID> seen14 = new HashSet<>();
        p1.items().forEach(e -> seen14.add(e.uuid()));
        p2.items().forEach(e -> seen14.add(e.uuid()));
        assertThat(seen14).containsExactlyInAnyOrderElementsOf(
                fourteen.stream().map(Entity::uuid).toList());

        // Non-multiple cursor pagination: 20 targets with limit=6 -> 4 pages, no duplicates.
        List<Entity> twenty = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            Entity u = entities.create(app.id(), "users",
                    MAPPER.createObjectNode().put("username", "u20-" + i).put("email", "u20-" + i + "@ex.com"));
            twenty.add(u);
            graph.connect(app.id(), dave, "follows20", u);
        }
        List<UUID> scanned20 = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            Page<Entity> page = graph.listOutgoing(app.id(), dave.uuid(), "follows20", 6, cursor);
            page.items().forEach(e -> scanned20.add(e.uuid()));
            cursor = page.cursor();
            pages++;
        } while (cursor != null);
        assertThat(pages).isEqualTo(4);
        assertThat(scanned20).hasSize(20)
                .containsExactlyInAnyOrderElementsOf(twenty.stream().map(Entity::uuid).toList());

        // Also connect incoming + multi-verb outgoing for cascade cleanup verification.
        graph.connect(app.id(), alex, "following", dave);
        graph.connect(app.id(), dave, "likes", post);

        entities.delete(app.id(), "users", dave.uuid().toString());
        graph.deleteIncidentEdges(app.id(), dave.uuid());

        assertThat(graph.listIncoming(app.id(), post.uuid(), "likes", 10, null).items()).isEmpty();
        assertThat(graph.listOutgoing(app.id(), alex.uuid(), "following", 10, null).items()).isEmpty();
        assertThat(session.execute(SimpleStatement.newInstance(
                "SELECT * FROM " + KEYSPACE + ".graph_edges_out WHERE app_id = ? AND src_entity_id = ? AND edge_type = ?",
                app.id(), dave.uuid(), "follows20")).all()).isEmpty();
        assertThat(session.execute(SimpleStatement.newInstance(
                "SELECT * FROM " + KEYSPACE + ".graph_edges_in WHERE app_id = ? AND dst_entity_id = ? AND edge_type = ?",
                app.id(), dave.uuid(), "following")).all()).isEmpty();
        assertThat(session.execute(SimpleStatement.newInstance(
                "SELECT * FROM " + KEYSPACE + ".graph_edges_lookup WHERE app_id = ? AND src_entity_id = ? AND edge_type = ?",
                app.id(), dave.uuid(), "likes")).all()).isEmpty();
        assertThat(session.execute(SimpleStatement.newInstance(
                "SELECT * FROM " + KEYSPACE + ".entity_edge_types WHERE app_id = ? AND entity_id = ?",
                app.id(), dave.uuid())).all()).isEmpty();
    }

    @Test
    void authRepositoryStoresAdminsCredentialsAndTokens() throws Exception {
        AuthRepository auth = new AuthRepository(session, KEYSPACE);

        AuthRepository.AdminUser admin = auth.createAdminUser("Ada", "ada@example.com", "Ada", "$argon2id$x");
        assertThat(admin.username()).isEqualTo("ada");
        assertThatThrownBy(() -> auth.createAdminUser("ADA", null, null, "h"))
                .isInstanceOf(ConflictException.class);
        assertThat(auth.findAdminUser("ada")).get().extracting(AuthRepository.AdminUser::sysadmin).isEqualTo(false);

        AuthRepository.AdminUser root = auth.upsertSysadmin("root", "h1");
        AuthRepository.AdminUser root2 = auth.upsertSysadmin("root", "h2");
        assertThat(root2.id()).isEqualTo(root.id());
        assertThat(auth.findAdminUser("root")).get()
                .extracting(AuthRepository.AdminUser::passwordHash).isEqualTo("h2");

        assertThat(auth.updateAdminPassword("ada", "$argon2id$new")).isTrue();
        assertThat(auth.findAdminUser("ada")).get()
                .extracting(AuthRepository.AdminUser::passwordHash).isEqualTo("$argon2id$new");
        assertThat(auth.updateAdminPassword("nobody", "h")).isFalse();
        assertThat(auth.findAdminUser("nobody")).isEmpty();

        auth.addOrgAdmin("authorg", "ada");
        assertThat(auth.isOrgAdmin("authorg", "ADA")).isTrue();
        assertThat(auth.listOrgAdmins("authorg")).containsExactly("ada");
        assertThat(auth.listAdminOrgs("ada")).containsExactly("authorg");
        auth.removeOrgAdmin("authorg", "ada");
        assertThat(auth.isOrgAdmin("authorg", "ada")).isFalse();

        UUID appId = UUID.randomUUID();
        auth.replaceClientCredential(AuthRepository.OwnerType.APP, "authorg", appId, "c1", "s1");
        auth.replaceClientCredential(AuthRepository.OwnerType.APP, "authorg", appId, "c2", "s2");
        assertThat(auth.findClientCredential("c1")).isEmpty();
        assertThat(auth.findClientCredential("c2")).get()
                .extracting(AuthRepository.ClientCredential::appId).isEqualTo(appId);
        assertThat(auth.listClientIds(AuthRepository.OwnerType.APP, "authorg", appId)).containsExactly("c2");

        UUID userId = com.datastax.oss.driver.api.core.uuid.Uuids.timeBased();
        auth.setUserPassword(appId, userId, "pw-hash");
        assertThat(auth.findUserPasswordHash(appId, userId)).contains("pw-hash");
        auth.deleteUserPassword(appId, userId);
        assertThat(auth.findUserPasswordHash(appId, userId)).isEmpty();

        auth.storeRefreshToken(new AuthRepository.RefreshToken(
                "rt1", "user", userId.toString(), "dave", "authorg", appId, java.time.Instant.now()), 60);
        assertThat(auth.findRefreshToken("rt1")).isPresent();
        assertThat(auth.consumeRefreshToken("rt1")).isTrue();
        assertThat(auth.consumeRefreshToken("rt1")).isFalse();

        auth.revokeAccessToken("jti-1", 1);
        assertThat(auth.isAccessTokenRevoked("jti-1")).isTrue();
        assertThat(auth.isAccessTokenRevoked("jti-2")).isFalse();
        Thread.sleep(2_500);
        assertThat(auth.isAccessTokenRevoked("jti-1")).as("revocation expires with its TTL").isFalse();
    }

    @Test
    void sessionVersionsStartAtZeroAndOnlyIncrease() {
        AuthRepository auth = new AuthRepository(session, KEYSPACE);
        String key = "user:" + UUID.randomUUID() + ":" + UUID.randomUUID();
        assertThat(auth.sessionVersion(key)).isZero();

        long first = auth.bumpSessionVersion(key);
        assertThat(first).isPositive();
        assertThat(auth.sessionVersion(key)).isEqualTo(first);

        long second = auth.bumpSessionVersion(key);
        assertThat(second).isGreaterThan(first);
        assertThat(auth.sessionVersion(key)).isEqualTo(second);
        assertThat(auth.sessionVersion(key + "x")).isZero();

        auth.storeRefreshToken(new AuthRepository.RefreshToken(
                "rt-sv", "user", "u", "dave", "org", UUID.randomUUID(), java.time.Instant.now(), second), 60);
        assertThat(auth.findRefreshToken("rt-sv")).get()
                .extracting(AuthRepository.RefreshToken::sessionVersion).isEqualTo(second);
    }

    @Test
    void rbacRepositoryLinksBothDirectionsAndCascades() {
        RbacRepository rbac = new RbacRepository(session, KEYSPACE);
        UUID appId = UUID.randomUUID();
        UUID user = com.datastax.oss.driver.api.core.uuid.Uuids.timeBased();
        UUID group = com.datastax.oss.driver.api.core.uuid.Uuids.timeBased();

        assertThat(rbac.isSeeded(appId)).isFalse();
        assertThat(rbac.markSeeded(appId)).isTrue();
        assertThat(rbac.markSeeded(appId)).isFalse();
        assertThat(rbac.isSeeded(appId)).isTrue();

        rbac.grantRolePermission(appId, "Editor", "get,put:/posts/**");
        rbac.grantRolePermission(appId, "editor", "delete:/posts/*");
        assertThat(rbac.listRolePermissions(appId, "EDITOR"))
                .containsExactlyInAnyOrder("get,put:/posts/**", "delete:/posts/*");
        rbac.revokeRolePermission(appId, "editor", "delete:/posts/*");
        assertThat(rbac.listRolePermissions(appId, "editor")).containsExactly("get,put:/posts/**");

        rbac.grantUserPermission(appId, user, "get:/secrets");
        assertThat(rbac.listUserPermissions(appId, user)).containsExactly("get:/secrets");

        rbac.assignUserRole(appId, user, "editor");
        rbac.assignGroupRole(appId, group, "editor");
        rbac.addGroupUser(appId, group, user);
        assertThat(rbac.listUserRoles(appId, user)).containsExactly("editor");
        assertThat(rbac.listRoleUsers(appId, "editor")).containsExactly(user);
        assertThat(rbac.listGroupRoles(appId, group)).containsExactly("editor");
        assertThat(rbac.listRoleGroups(appId, "editor")).containsExactly(group);
        assertThat(rbac.listGroupUsers(appId, group)).containsExactly(user);
        assertThat(rbac.listUserGroups(appId, user)).containsExactly(group);

        rbac.deleteRole(appId, "editor");
        assertThat(rbac.listRolePermissions(appId, "editor")).isEmpty();
        assertThat(rbac.listUserRoles(appId, user)).isEmpty();
        assertThat(rbac.listGroupRoles(appId, group)).isEmpty();
        assertThat(rbac.listGroupUsers(appId, group)).containsExactly(user);

        rbac.deleteUser(appId, user);
        assertThat(rbac.listGroupUsers(appId, group)).isEmpty();
        assertThat(rbac.listUserPermissions(appId, user)).isEmpty();

        rbac.assignGroupRole(appId, group, "viewer");
        rbac.addGroupUser(appId, group, user);
        rbac.deleteGroup(appId, group);
        assertThat(rbac.listRoleGroups(appId, "viewer")).isEmpty();
        assertThat(rbac.listUserGroups(appId, user)).isEmpty();
    }

    @Test
    void feedsAreNewestFirstPagedIdempotentAndFannedOutInChunks() {
        Application app = tenants.createApplication(
                tenants.createOrganization("FeedOrg").name(), "feeds");
        UUID appId = app.id();
        RbacRepository rbac = new RbacRepository(session, KEYSPACE);
        FeedRepository feeds = new FeedRepository(session, KEYSPACE, entities);
        ActivityFanout fanout = new ActivityFanout(feeds, graph, rbac);

        ObjectNode userJson = MAPPER.createObjectNode().put("username", "author");
        Entity author = entities.create(appId, "users", userJson);

        List<Entity> activities = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Entity a = entities.create(appId, FeedRepository.ACTIVITIES,
                    MAPPER.createObjectNode().put("verb", "post").put("content", "n" + i));
            activities.add(a);
            feeds.addToSource(appId, author.uuid(), a.uuid());
        }

        // Newest first, cursor paged, with no repeats.
        Page<Entity> p1 = feeds.listBySource(appId, author.uuid(), 3, null);
        assertThat(p1.items()).extracting(e -> e.properties().get("content").asText())
                .containsExactly("n4", "n3", "n2");
        assertThat(p1.cursor()).isNotNull();
        Page<Entity> p2 = feeds.listBySource(appId, author.uuid(), 3, p1.cursor());
        assertThat(p2.items()).extracting(e -> e.properties().get("content").asText())
                .containsExactly("n1", "n0");
        assertThat(p2.cursor()).isNull();

        // Followers: more than one fan-out chunk, written twice (redelivery) without duplicates.
        int followers = ActivityFanout.CHUNK_SIZE + 25;
        List<Entity> follower = new ArrayList<>();
        for (int i = 0; i < followers; i++) {
            Entity f = entities.create(appId, "users", MAPPER.createObjectNode().put("username", "f" + i));
            graph.connect(appId, f, "following", author);
            follower.add(f);
        }
        Entity bystander = entities.create(appId, "users", MAPPER.createObjectNode().put("username", "by"));
        Entity latest = activities.getLast();
        assertThat(fanout.fanOut(appId, latest.uuid(), "users", author.uuid())).isEqualTo(followers);
        assertThat(fanout.fanOut(appId, latest.uuid(), "users", author.uuid())).isEqualTo(followers);
        assertThat(feeds.listFeed(appId, follower.getFirst().uuid(), 10, null).items())
                .extracting(Entity::uuid).containsExactly(latest.uuid());
        assertThat(feeds.listFeed(appId, follower.getLast().uuid(), 10, null).items()).hasSize(1);
        assertThat(feeds.listFeed(appId, bystander.uuid(), 10, null).items()).isEmpty();

        // Group fan-out reaches the members.
        Entity group = entities.create(appId, "groups", MAPPER.createObjectNode().put("path", "crew"));
        rbac.addGroupUser(appId, group.uuid(), bystander.uuid());
        assertThat(fanout.fanOut(appId, activities.getFirst().uuid(), "groups", group.uuid())).isEqualTo(1);
        assertThat(feeds.listFeed(appId, bystander.uuid(), 10, null).items()).hasSize(1);

        // A deleted activity dangles in the feed rows and is skipped on read.
        entities.delete(appId, FeedRepository.ACTIVITIES, latest.uuid().toString());
        assertThat(feeds.listFeed(appId, follower.getFirst().uuid(), 10, null).items()).isEmpty();
        assertThat(feeds.listBySource(appId, author.uuid(), 10, null).items()).hasSize(4);

        feeds.deleteOwner(appId, author.uuid());
        assertThat(feeds.listBySource(appId, author.uuid(), 10, null).items()).isEmpty();
    }

    @Test
    void countersLandInTheBucketOfEachResolution() {
        Application app = tenants.createApplication(
                tenants.createOrganization("counterorg").name(),
                "metrics");
        // 2026-03-15T10:30:00Z and 2026-03-15T10:45:20Z share an hour and a day, not a minute.
        long t1 = java.time.Instant.parse("2026-03-15T10:30:00Z").toEpochMilli();
        long t2 = java.time.Instant.parse("2026-03-15T10:45:20Z").toEpochMilli();
        long t3 = java.time.Instant.parse("2026-03-16T00:00:01Z").toEpochMilli();

        counters.increment(app.id(), "hits", 1, t1);
        counters.increment(app.id(), "hits", 2, t2);
        counters.increment(app.id(), "hits", 5, t3);
        counters.increment(app.id(), "signups", 3, t1);

        long minute1 = java.time.Instant.parse("2026-03-15T10:30:00Z").toEpochMilli();
        long minute2 = java.time.Instant.parse("2026-03-15T10:45:00Z").toEpochMilli();
        assertThat(counters.read(app.id(), "hits", CounterResolution.MINUTE, t1, t3))
                .containsExactly(
                        java.util.Map.entry(minute1, 1L),
                        java.util.Map.entry(minute2, 2L),
                        java.util.Map.entry(java.time.Instant.parse("2026-03-16T00:00:00Z").toEpochMilli(), 5L));

        long hour = java.time.Instant.parse("2026-03-15T10:00:00Z").toEpochMilli();
        long day = java.time.Instant.parse("2026-03-15T00:00:00Z").toEpochMilli();
        long month = java.time.Instant.parse("2026-03-01T00:00:00Z").toEpochMilli();
        assertThat(counters.read(app.id(), "hits", CounterResolution.HOUR, t1, t2))
                .containsExactly(java.util.Map.entry(hour, 3L));
        assertThat(counters.read(app.id(), "hits", CounterResolution.DAY, t1, t3))
                .containsExactly(
                        java.util.Map.entry(day, 3L),
                        java.util.Map.entry(day + 86_400_000L, 5L));
        assertThat(counters.read(app.id(), "hits", CounterResolution.MONTH, t1, t3))
                .containsExactly(java.util.Map.entry(month, 8L));
        assertThat(counters.read(app.id(), "hits", CounterResolution.ALL, 0, Long.MAX_VALUE))
                .containsExactly(java.util.Map.entry(0L, 8L));

        // Values outside the requested range are not returned.
        assertThat(counters.read(app.id(), "hits", CounterResolution.DAY, t3 + 86_400_000L, t3 + 2 * 86_400_000L))
                .isEmpty();
        assertThat(counters.read(app.id(), "unknown", CounterResolution.ALL, 0, Long.MAX_VALUE)).isEmpty();

        assertThat(counters.listNames(app.id())).containsExactly("hits", "signups");
        assertThat(counters.listNames(tenants.createApplication(
                tenants.createOrganization("counterother").name(), "empty").id())).isEmpty();

        // More than MAX_BUCKETS populated buckets in range: rejected, not silently truncated.
        Application busy = tenants.createApplication(
                tenants.createOrganization("counterbusy").name(), "many");
        long base = java.time.Instant.parse("2026-01-01T00:00:00Z").toEpochMilli();
        for (int i = 0; i <= CounterRepository.MAX_BUCKETS; i++) {
            counters.increment(busy.id(), "ticks", 1, base + i * 60_000L);
        }
        assertThatThrownBy(() -> counters.read(busy.id(), "ticks", CounterResolution.MINUTE,
                base, base + CounterRepository.MAX_BUCKETS * 60_000L))
                .isInstanceOf(BadRequestException.class);
        assertThat(counters.read(busy.id(), "ticks", CounterResolution.MINUTE,
                base, base + 9 * 60_000L)).hasSize(10);
    }
}
