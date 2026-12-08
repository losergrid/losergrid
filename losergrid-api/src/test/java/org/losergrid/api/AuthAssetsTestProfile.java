package org.losergrid.api;

import java.util.List;

/** Cassandra 5 and RustFS with OAuth 2.0 and RBAC enforced. */
public class AuthAssetsTestProfile extends AuthTestProfile {

    @Override
    public List<TestResourceEntry> testResources() {
        return List.of(
                new TestResourceEntry(CassandraTestResource.class),
                new TestResourceEntry(RustFsTestResource.class));
    }
}
