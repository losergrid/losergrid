package org.losergrid.api.health;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.apache.solr.client.solrj.response.SolrPingResponse;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.HealthCheckResponseBuilder;
import org.eclipse.microprofile.health.Readiness;
import org.losergrid.api.config.IndexingPipeline;

@Readiness
@ApplicationScoped
public class SolrHealthCheck implements HealthCheck {

    private final IndexingPipeline pipeline;

    @Inject
    public SolrHealthCheck(IndexingPipeline pipeline) {
        this.pipeline = pipeline;
    }

    @Override
    public HealthCheckResponse call() {
        HealthCheckResponseBuilder builder = HealthCheckResponse.named("solr");
        if (!pipeline.isSolrEnabled() || pipeline.solrClient() == null) {
            return builder.up().withData("status", "disabled").build();
        }
        try {
            SolrPingResponse ping = pipeline.solrClient().ping(pipeline.solrCollection());
            if (ping.getStatus() == 0) {
                return builder.up().withData("collection", pipeline.solrCollection()).build();
            }
            return builder.down().withData("status", ping.getStatus()).build();
        } catch (Exception e) {
            return builder.down().withData("error", e.getMessage()).build();
        }
    }
}
