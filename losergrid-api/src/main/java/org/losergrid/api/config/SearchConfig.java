package org.losergrid.api.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

@ConfigMapping(prefix = "losergrid.search")
public interface SearchConfig {

    @WithDefault("true")
    boolean enabled();

    @WithDefault("opensearch")
    String backend();
}
