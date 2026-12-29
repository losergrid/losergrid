package org.losergrid.api.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.time.Duration;
import java.util.Optional;

@ConfigMapping(prefix = "losergrid.opensearch")
public interface OpenSearchConfig {

    @WithDefault("true")
    boolean enabled();

    @WithDefault("http://localhost:9200")
    String url();

    @WithDefault("losergrid")
    String index();

    Optional<String> username();

    Optional<String> password();

    @WithDefault("PT5M")
    Duration pitKeepAlive();

    @WithDefault("1000")
    int maxFieldsPerApp();
}
