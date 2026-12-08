package org.losergrid.api.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.util.Optional;

@ConfigMapping(prefix = "losergrid.s3")
public interface S3Config {

    @WithDefault("true")
    boolean enabled();

    @WithDefault("http://localhost:9000")
    String endpoint();

    @WithDefault("us-east-1")
    String region();

    @WithDefault("losergrid-assets")
    String bucket();

    Optional<String> accessKey();

    Optional<String> secretKey();

    /** Path-style addressing ({@code endpoint/bucket/key}), required by RustFS and MinIO. */
    @WithDefault("true")
    boolean pathStyle();

    /** Creates the bucket at startup if it does not exist. */
    @WithDefault("true")
    boolean createBucket();

    /** Largest binary asset accepted, in bytes. */
    @WithDefault("104857600")
    long maxAssetSize();
}
