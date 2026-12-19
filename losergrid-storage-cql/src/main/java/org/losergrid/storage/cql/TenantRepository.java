package org.losergrid.storage.cql;

import com.datastax.oss.driver.api.core.CqlIdentifier;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.cql.ResultSet;
import com.datastax.oss.driver.api.core.cql.Row;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.losergrid.core.exception.ConflictException;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.model.Application;
import org.losergrid.core.model.CollectionNames;
import org.losergrid.core.model.Organization;

/**
 * Pure CQL repository for organizations and tenant applications.
 *
 * <p><b>Immutability invariant:</b> applications are immutable once created (there is no rename,
 * update, or delete). {@code ApplicationResolver} in {@code losergrid-api} relies on this to cache
 * application lookups per node for {@code losergrid.auth.app-cache-ttl} (default 5 minutes). If
 * application deletion or renaming is ever added here, update that caching strategy so other nodes
 * cannot route requests to a stale {@code app_id}.
 */
public final class TenantRepository {

    private final CqlSession session;
    private final PreparedStatement insertOrg;
    private final PreparedStatement selectOrg;
    private final PreparedStatement listOrgs;
    private final PreparedStatement insertApp;
    private final PreparedStatement selectApp;
    private final PreparedStatement listApps;
    private final PreparedStatement insertAppById;
    private final PreparedStatement selectAppById;

    public TenantRepository(CqlSession session, String keyspace) {
        this.session = Objects.requireNonNull(session, "session");
        CqlIdentifier ks = CqlIdentifier.fromInternal(Objects.requireNonNull(keyspace, "keyspace"));
        String ksName = ks.asCql(true);

        this.insertOrg = session.prepare(SimpleStatement.newInstance(
                "INSERT INTO organizations (org_name, org_id, created_at) VALUES (?, ?, ?) IF NOT EXISTS")
                .setKeyspace(ks));
        this.selectOrg = session.prepare(SimpleStatement.newInstance(
                "SELECT org_name, org_id, created_at FROM organizations WHERE org_name = ?")
                .setKeyspace(ks));
        this.listOrgs = session.prepare(SimpleStatement.newInstance(
                "SELECT org_name, org_id, created_at FROM organizations")
                .setKeyspace(ks));

        this.insertApp = session.prepare(SimpleStatement.newInstance(
                "INSERT INTO tenants (org_name, app_name, app_id, created_at) VALUES (?, ?, ?, ?) IF NOT EXISTS")
                .setKeyspace(ks));
        this.selectApp = session.prepare(SimpleStatement.newInstance(
                "SELECT org_name, app_name, app_id, created_at FROM tenants WHERE org_name = ? AND app_name = ?")
                .setKeyspace(ks));
        this.listApps = session.prepare(SimpleStatement.newInstance(
                "SELECT org_name, app_name, app_id, created_at FROM tenants WHERE org_name = ?")
                .setKeyspace(ks));
        this.insertAppById = session.prepare(
                "INSERT INTO " + ksName + ".apps_by_id (app_id, org_name, app_name, created_at) VALUES (?, ?, ?, ?)");
        this.selectAppById = session.prepare(
                "SELECT app_id, org_name, app_name, created_at FROM " + ksName + ".apps_by_id WHERE app_id = ?");
    }

    public Organization createOrganization(String rawOrgName) {
        String orgName = CollectionNames.normalizeOrgName(rawOrgName);
        UUID orgId = UUID.randomUUID();
        Instant now = Instant.now();

        ResultSet rs = session.execute(insertOrg.bind(orgName, orgId, now));
        if (!rs.wasApplied()) {
            throw new ConflictException("organization_exists",
                    "Organization '" + orgName + "' already exists");
        }
        return new Organization(orgId, orgName, now);
    }

    public Optional<Organization> findOrganization(String rawOrgName) {
        String orgName = CollectionNames.normalizeOrgName(rawOrgName);
        Row row = session.execute(selectOrg.bind(orgName)).one();
        return row == null ? Optional.empty() : Optional.of(mapOrganization(row));
    }

    public List<Organization> listOrganizations() {
        List<Organization> orgs = new ArrayList<>();
        for (Row row : session.execute(listOrgs.bind())) {
            orgs.add(mapOrganization(row));
        }
        orgs.sort(Comparator.comparing(Organization::name));
        return List.copyOf(orgs);
    }

    public Application createApplication(String rawOrgName, String rawAppName) {
        String orgName = CollectionNames.normalizeOrgName(rawOrgName);
        String appName = CollectionNames.normalizeTenantSlug(rawAppName, "application");

        if (findOrganization(orgName).isEmpty()) {
            throw new NotFoundException("organization_not_found",
                    "Organization '" + orgName + "' not found");
        }

        UUID appId = UUID.randomUUID();
        Instant now = Instant.now();
        ResultSet rs = session.execute(insertApp.bind(orgName, appName, appId, now));
        if (!rs.wasApplied()) {
            throw new ConflictException("application_exists",
                    "Application '" + orgName + "/" + appName + "' already exists");
        }
        session.execute(insertAppById.bind(appId, orgName, appName, now));
        return new Application(appId, orgName, appName, now);
    }

    public Optional<Application> findApplication(String rawOrgName, String rawAppName) {
        String orgName = CollectionNames.normalizeOrgName(rawOrgName);
        String appName = CollectionNames.normalizeTenantSlug(rawAppName, "application");
        Row row = session.execute(selectApp.bind(orgName, appName)).one();
        return row == null ? Optional.empty() : Optional.of(mapApplication(row));
    }

    public Optional<Application> findApplicationById(UUID appId) {
        Objects.requireNonNull(appId, "appId");
        Row row = session.execute(selectAppById.bind(appId)).one();
        return row == null ? Optional.empty() : Optional.of(mapApplication(row));
    }

    public List<Application> listApplications(String rawOrgName) {
        String orgName = CollectionNames.normalizeOrgName(rawOrgName);
        if (findOrganization(orgName).isEmpty()) {
            throw new NotFoundException("organization_not_found",
                    "Organization '" + orgName + "' not found");
        }
        List<Application> apps = new ArrayList<>();
        for (Row row : session.execute(listApps.bind(orgName))) {
            apps.add(mapApplication(row));
        }
        return List.copyOf(apps);
    }

    private static Organization mapOrganization(Row row) {
        return new Organization(
                row.getUuid("org_id"),
                row.getString("org_name"),
                row.getInstant("created_at"));
    }

    private static Application mapApplication(Row row) {
        return new Application(
                row.getUuid("app_id"),
                row.getString("org_name"),
                row.getString("app_name"),
                row.getInstant("created_at"));
    }
}
