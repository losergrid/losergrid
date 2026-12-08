package org.losergrid.api.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

@ConfigMapping(prefix = "losergrid.solr")
public interface SolrConfig {

    @WithDefault("true")
    boolean enabled();

    @WithDefault("http://localhost:8983/solr")
    String url();

    @WithDefault("losergrid")
    String collection();
}
