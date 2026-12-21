package org.losergrid.search.solr;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.impl.HttpJdkSolrClient;
import org.apache.solr.client.solrj.request.CollectionAdminRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.losergrid.search.SearchBackend;
import org.losergrid.search.contract.AbstractSearchBackendContractIT;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.solr.SolrContainer;
import org.testcontainers.utility.MountableFile;

@Testcontainers
class SolrSearchBackendContractIT extends AbstractSearchBackendContractIT {

    private static final String COLLECTION = "losergrid";

    @Container
    static final SolrContainer solrContainer = new SolrContainer("solr:9")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(resolveSolrConfigDir()),
                    "/opt/losergrid-solr/conf")
            .withStartupTimeout(Duration.ofMinutes(3));

    private static SolrSearchBackend backend;

    @BeforeAll
    static void setUpBackend() throws Exception {
        var upconfig = solrContainer.execInContainer(
                "solr", "zk", "upconfig",
                "-n", COLLECTION,
                "-d", "/opt/losergrid-solr/conf",
                "-z", "localhost:9983");
        if (upconfig.getExitCode() != 0) {
            throw new IllegalStateException("solr zk upconfig failed: " + upconfig.getStderr());
        }

        String solrUrl = "http://" + solrContainer.getHost() + ":" + solrContainer.getSolrPort() + "/solr";
        try (SolrClient admin = new HttpJdkSolrClient.Builder(solrUrl)
                .withConnectionTimeout(10, TimeUnit.SECONDS)
                .withRequestTimeout(30, TimeUnit.SECONDS)
                .build()) {
            CollectionAdminRequest.createCollection(COLLECTION, COLLECTION, 1, 1)
                    .setRouterName("compositeId")
                    .process(admin);
        }

        backend = SolrSearchBackend.connect(solrUrl, COLLECTION);
    }

    @AfterAll
    static void tearDownBackend() {
        if (backend != null) {
            backend.close();
        }
    }

    @Override
    protected SearchBackend backend() {
        return backend;
    }

    private static Path resolveSolrConfigDir() {
        Path nested = Path.of("../solr/configset/losergrid/conf");
        if (Files.isDirectory(nested)) {
            return nested.toAbsolutePath().normalize();
        }
        return Path.of("solr/configset/losergrid/conf").toAbsolutePath().normalize();
    }
}
