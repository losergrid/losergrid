package org.losergrid.api.asset;

import io.quarkus.runtime.Startup;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import org.jboss.logging.Logger;
import org.losergrid.api.config.S3Config;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.exception.PayloadTooLargeException;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * Binary entity assets in S3-compatible storage (RustFS locally), stored under
 * {@code {appId}/{entityId}}. Cassandra keeps only the {@code file-metadata}.
 */
@Startup
@ApplicationScoped
public class AssetStore {

    private static final Logger LOG = Logger.getLogger(AssetStore.class);

    /** Result of an upload. {@code checksum} is the hex MD5 of the bytes, as in Usergrid. */
    public record Stored(String etag, String checksum, long contentLength) {
    }

    private final S3Config config;
    private S3Client s3;

    @Inject
    public AssetStore(S3Config config) {
        this.config = config;
    }

    @PostConstruct
    void init() {
        if (!config.enabled()) {
            return;
        }
        var builder = S3Client.builder()
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .endpointOverride(URI.create(config.endpoint()))
                .region(Region.of(config.region()))
                .forcePathStyle(config.pathStyle())
                // Send a plain Content-Length body; S3-compatible stores vary in aws-chunked support.
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED);
        if (config.accessKey().isPresent() && config.secretKey().isPresent()) {
            builder.credentialsProvider(StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(config.accessKey().get(), config.secretKey().get())));
        } else {
            builder.credentialsProvider(DefaultCredentialsProvider.builder().build());
        }
        this.s3 = builder.build();

        if (config.createBucket()) {
            try {
                s3.headBucket(HeadBucketRequest.builder().bucket(config.bucket()).build());
            } catch (NoSuchBucketException e) {
                s3.createBucket(b -> b.bucket(config.bucket()));
                LOG.infof("Created S3 bucket '%s'", config.bucket());
            } catch (S3Exception e) {
                if (e.statusCode() == 404) {
                    s3.createBucket(b -> b.bucket(config.bucket()));
                    LOG.infof("Created S3 bucket '%s'", config.bucket());
                } else {
                    throw e;
                }
            }
        }
    }

    @PreDestroy
    void close() {
        if (s3 != null) {
            s3.close();
        }
    }

    public boolean isEnabled() {
        return config.enabled() && s3 != null;
    }

    public long maxAssetSize() {
        return config.maxAssetSize();
    }

    public static String key(UUID appId, UUID entityId) {
        return appId + "/" + entityId;
    }

    /**
     * Streams {@code body} to S3. With a known length the bytes go straight through; without one
     * they are spooled to a temporary file first (S3 needs the length up front).
     */
    public Stored put(UUID appId, UUID entityId, String contentType, InputStream body, long contentLength) {
        ensureEnabled();
        Objects.requireNonNull(body, "body");
        if (contentLength > config.maxAssetSize()) {
            throw tooLarge();
        }
        MessageDigest md5 = md5();
        try (DigestInputStream in = new DigestInputStream(body, md5)) {
            String etag;
            long length;
            if (contentLength >= 0) {
                etag = putObject(appId, entityId, contentType, RequestBody.fromInputStream(in, contentLength));
                length = contentLength;
            } else {
                Path tmp = Files.createTempFile("losergrid-asset-", ".bin");
                try {
                    length = Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                    if (length > config.maxAssetSize()) {
                        throw tooLarge();
                    }
                    etag = putObject(appId, entityId, contentType, RequestBody.fromFile(tmp));
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }
            return new Stored(stripQuotes(etag), HexFormat.of().formatHex(md5.digest()), length);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to upload asset", e);
        }
    }

    private String putObject(UUID appId, UUID entityId, String contentType, RequestBody body) {
        return s3.putObject(b -> b.bucket(config.bucket())
                        .key(key(appId, entityId))
                        .contentType(contentType),
                body).eTag();
    }

    /** Opens the stored bytes. The caller must close the stream. */
    public ResponseInputStream<GetObjectResponse> get(UUID appId, UUID entityId) {
        ensureEnabled();
        try {
            return s3.getObject(b -> b.bucket(config.bucket()).key(key(appId, entityId)));
        } catch (NoSuchKeyException e) {
            throw new NotFoundException("asset_not_found", "No binary asset is stored for entity " + entityId);
        }
    }

    /** Deletes the stored bytes, if any. */
    public void delete(UUID appId, UUID entityId) {
        if (!isEnabled()) {
            return;
        }
        try {
            s3.deleteObject(b -> b.bucket(config.bucket()).key(key(appId, entityId)));
        } catch (RuntimeException e) {
            LOG.warnf(e, "Failed to delete asset %s", key(appId, entityId));
        }
    }

    private void ensureEnabled() {
        if (!isEnabled()) {
            throw new BadRequestException("assets_disabled", "Binary assets are not enabled on this server");
        }
    }

    private static PayloadTooLargeException tooLarge() {
        return new PayloadTooLargeException("asset_too_large", "Binary asset exceeds the maximum size");
    }

    private static MessageDigest md5() {
        try {
            return MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String stripQuotes(String etag) {
        if (etag == null) {
            return null;
        }
        return etag.length() >= 2 && etag.startsWith("\"") && etag.endsWith("\"")
                ? etag.substring(1, etag.length() - 1) : etag;
    }
}
