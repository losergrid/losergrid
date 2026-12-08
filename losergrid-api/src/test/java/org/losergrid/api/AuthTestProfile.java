package org.losergrid.api;

import io.quarkus.test.junit.QuarkusTestProfile;
import java.util.List;
import java.util.Map;

/** Cassandra 5 with OAuth 2.0 and RBAC enforced. */
public class AuthTestProfile implements QuarkusTestProfile {

    public static final String SUPERUSER = "superuser";
    public static final String SUPERUSER_PASSWORD = "S3cret-superuser";

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of(
                "losergrid.auth.enabled", "true",
                "losergrid.auth.superuser.username", SUPERUSER,
                "losergrid.auth.superuser.password", SUPERUSER_PASSWORD);
    }

    @Override
    public List<TestResourceEntry> testResources() {
        return List.of(new TestResourceEntry(CassandraTestResource.class));
    }
}
