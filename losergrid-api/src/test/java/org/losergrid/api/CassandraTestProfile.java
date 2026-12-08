package org.losergrid.api;

import io.quarkus.test.junit.QuarkusTestProfile;
import java.util.List;

/** Test profile enabling a live Cassandra 5 container via {@link CassandraTestResource}. */
public class CassandraTestProfile implements QuarkusTestProfile {

    @Override
    public List<TestResourceEntry> testResources() {
        return List.of(new TestResourceEntry(CassandraTestResource.class));
    }
}
