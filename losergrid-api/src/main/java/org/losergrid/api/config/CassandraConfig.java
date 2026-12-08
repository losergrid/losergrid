package org.losergrid.api.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

@ConfigMapping(prefix = "losergrid.cassandra")
public interface CassandraConfig {

    @WithDefault("true")
    boolean enabled();

    @WithDefault("localhost:9042")
    String contactPoints();

    @WithDefault("datacenter1")
    String localDatacenter();

    @WithDefault("losergrid")
    String keyspace();

    @WithDefault("{'class': 'SimpleStrategy', 'replication_factor': 1}")
    String replication();

    @WithDefault("true")
    boolean migrateOnStartup();
}
