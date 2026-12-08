package org.losergrid.api.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

@ConfigMapping(prefix = "losergrid.nats")
public interface NatsConfig {

    @WithDefault("true")
    boolean enabled();

    @WithDefault("nats://localhost:4222")
    String url();

    @WithDefault("true")
    boolean indexerEnabled();
}
