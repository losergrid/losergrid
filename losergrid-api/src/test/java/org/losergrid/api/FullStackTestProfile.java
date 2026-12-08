package org.losergrid.api;

import io.quarkus.test.junit.QuarkusTestProfile;
import java.util.List;

/** Test profile enabling live Cassandra 5, SolrCloud 9, and NATS JetStream containers. */
public class FullStackTestProfile implements QuarkusTestProfile {

    @Override
    public List<TestResourceEntry> testResources() {
        return List.of(new TestResourceEntry(FullStackTestResource.class));
    }
}
