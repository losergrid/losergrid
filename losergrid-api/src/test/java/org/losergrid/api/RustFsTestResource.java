package org.losergrid.api;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.time.Duration;
import java.util.Map;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/** Starts RustFS (S3-compatible, Apache 2.0) for binary asset tests. */
public class RustFsTestResource implements QuarkusTestResourceLifecycleManager {

    static final String ACCESS_KEY = "losergrid";
    static final String SECRET_KEY = "losergrid-test-secret";

    private GenericContainer<?> rustfs;

    @Override
    public Map<String, String> start() {
        rustfs = new GenericContainer<>("rustfs/rustfs:latest")
                .withEnv("RUSTFS_VOLUMES", "/data")
                .withEnv("RUSTFS_ADDRESS", "0.0.0.0:9000")
                .withEnv("RUSTFS_ACCESS_KEY", ACCESS_KEY)
                .withEnv("RUSTFS_SECRET_KEY", SECRET_KEY)
                .withEnv("RUSTFS_CONSOLE_ENABLE", "false")
                .withExposedPorts(9000)
                .waitingFor(Wait.forListeningPort())
                .withStartupTimeout(Duration.ofMinutes(2));
        rustfs.start();
        return Map.of(
                "losergrid.s3.enabled", "true",
                "losergrid.s3.endpoint", "http://" + rustfs.getHost() + ":" + rustfs.getMappedPort(9000),
                "losergrid.s3.bucket", "losergrid-it",
                "losergrid.s3.access-key", ACCESS_KEY,
                "losergrid.s3.secret-key", SECRET_KEY,
                "losergrid.s3.max-asset-size", "8388608");
    }

    @Override
    public void stop() {
        if (rustfs != null) {
            rustfs.stop();
        }
    }
}
