package org.losergrid.api.config;

import com.datastax.oss.driver.api.core.ssl.ProgrammaticSslEngineFactory;
import com.datastax.oss.driver.api.core.ssl.SslEngineFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.Optional;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;

/**
 * Validates {@link CassandraConfig} authentication and TLS settings and builds the driver
 * credentials and {@link SslEngineFactory} before opening any connection.
 *
 * <p>Empty strings are treated as unset (so unset compose environment variables like
 * {@code ${LOSERGRID_CASSANDRA_USERNAME:-}} keep default behavior). Passwords are never logged or
 * included in exception messages.
 */
final class CassandraClientConfig {

    record Credentials(String username, String password) {
        @Override
        public String toString() {
            return "Credentials[username=" + username + ", password=<redacted>]";
        }
    }

    record ResolvedSecurity(Optional<Credentials> credentials, Optional<SslEngineFactory> sslEngineFactory) {
    }

    private CassandraClientConfig() {
    }

    static ResolvedSecurity validateAndBuild(CassandraConfig config) {
        Optional<Credentials> credentials = resolveCredentials(config);
        Optional<SslEngineFactory> sslEngineFactory = resolveSslEngineFactory(config.tls());
        return new ResolvedSecurity(credentials, sslEngineFactory);
    }

    private static Optional<Credentials> resolveCredentials(CassandraConfig config) {
        Optional<String> username = nonEmpty(config.username());
        Optional<String> password = nonEmpty(config.password());

        if (username.isPresent() && username.get().isBlank()) {
            throw new IllegalArgumentException("losergrid.cassandra.username must not be blank");
        }
        if (username.isPresent() && password.isEmpty()) {
            throw new IllegalArgumentException(
                    "losergrid.cassandra.password must be set when losergrid.cassandra.username is configured");
        }
        if (password.isPresent() && username.isEmpty()) {
            throw new IllegalArgumentException(
                    "losergrid.cassandra.username must be set when losergrid.cassandra.password is configured");
        }
        return username.map(u -> new Credentials(u, password.get()));
    }

    private static Optional<SslEngineFactory> resolveSslEngineFactory(CassandraConfig.Tls tls) {
        Optional<String> truststorePath = nonEmpty(tls.truststorePath());
        Optional<String> truststorePassword = nonEmpty(tls.truststorePassword());
        Optional<String> keystorePath = nonEmpty(tls.keystorePath());
        Optional<String> keystorePassword = nonEmpty(tls.keystorePassword());

        if (!tls.enabled()) {
            if (truststorePath.isPresent()
                    || truststorePassword.isPresent()
                    || keystorePath.isPresent()
                    || keystorePassword.isPresent()) {
                throw new IllegalArgumentException(
                        "losergrid.cassandra.tls.enabled must be true when TLS truststore or keystore settings are configured");
            }
            if (!tls.hostnameVerification()) {
                throw new IllegalArgumentException(
                        "losergrid.cassandra.tls.hostname-verification cannot be disabled when losergrid.cassandra.tls.enabled is false");
            }
            return Optional.empty();
        }

        if (truststorePath.isPresent() && truststorePath.get().isBlank()) {
            throw new IllegalArgumentException("losergrid.cassandra.tls.truststore-path must not be blank");
        }
        if (truststorePassword.isPresent() && truststorePath.isEmpty()) {
            throw new IllegalArgumentException(
                    "losergrid.cassandra.tls.truststore-path must be set when losergrid.cassandra.tls.truststore-password is configured");
        }
        if (keystorePath.isPresent() && keystorePath.get().isBlank()) {
            throw new IllegalArgumentException("losergrid.cassandra.tls.keystore-path must not be blank");
        }
        if (keystorePath.isPresent() && keystorePassword.isEmpty()) {
            throw new IllegalArgumentException(
                    "losergrid.cassandra.tls.keystore-password must be set when losergrid.cassandra.tls.keystore-path is configured");
        }
        if (keystorePassword.isPresent() && keystorePath.isEmpty()) {
            throw new IllegalArgumentException(
                    "losergrid.cassandra.tls.keystore-path must be set when losergrid.cassandra.tls.keystore-password is configured");
        }

        SSLContext sslContext = buildSslContext(truststorePath, truststorePassword, keystorePath, keystorePassword);
        // Use ProgrammaticSslEngineFactory instead of withSslContext(), because withSslContext()
        // disables hostname verification by default in the Java driver 4.x.
        return Optional.of(new ProgrammaticSslEngineFactory(sslContext, null, tls.hostnameVerification()));
    }

    private static SSLContext buildSslContext(
            Optional<String> truststorePath,
            Optional<String> truststorePassword,
            Optional<String> keystorePath,
            Optional<String> keystorePassword) {
        if (truststorePath.isEmpty() && keystorePath.isEmpty()) {
            try {
                return SSLContext.getDefault();
            } catch (GeneralSecurityException e) {
                throw new IllegalArgumentException("Failed to initialize default JVM SSLContext for Cassandra TLS", e);
            }
        }

        TrustManager[] trustManagers = null;
        if (truststorePath.isPresent()) {
            trustManagers = loadTrustManagers(Path.of(truststorePath.get()), truststorePassword);
        }

        KeyManager[] keyManagers = null;
        if (keystorePath.isPresent()) {
            keyManagers = loadKeyManagers(Path.of(keystorePath.get()), keystorePassword.get());
        }

        try {
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(keyManagers, trustManagers, null);
            return sslContext;
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Failed to initialize SSLContext for Cassandra TLS", e);
        }
    }

    private static TrustManager[] loadTrustManagers(Path path, Optional<String> password) {
        ensureReadableFile("truststore", path);
        char[] pwChars = password.map(String::toCharArray).orElse(null);
        try {
            KeyStore trustStore = KeyStore.getInstance(path.toFile(), pwChars);
            if (!hasEntry(trustStore, true)) {
                throw new IllegalArgumentException(
                        "Cassandra TLS truststore contains no trusted certificate entries: " + path);
            }
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(trustStore);
            return tmf.getTrustManagers();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalArgumentException(
                    "Failed to load Cassandra TLS truststore: " + path + " (" + e.getClass().getSimpleName() + ")",
                    null);
        } finally {
            if (pwChars != null) {
                Arrays.fill(pwChars, '\0');
            }
        }
    }

    private static KeyManager[] loadKeyManagers(Path path, String password) {
        ensureReadableFile("keystore", path);
        char[] pwChars = password.toCharArray();
        try {
            KeyStore keyStore = KeyStore.getInstance(path.toFile(), pwChars);
            if (!hasEntry(keyStore, false)) {
                throw new IllegalArgumentException(
                        "Cassandra TLS keystore contains no private key entries: " + path);
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(keyStore, pwChars);
            return kmf.getKeyManagers();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalArgumentException(
                    "Failed to load Cassandra TLS keystore: " + path + " (" + e.getClass().getSimpleName() + ")",
                    null);
        } finally {
            Arrays.fill(pwChars, '\0');
        }
    }

    private static void ensureReadableFile(String kind, Path path) {
        if (!Files.isRegularFile(path) || !Files.isReadable(path)) {
            throw new IllegalArgumentException("Cassandra TLS " + kind + " is missing or unreadable: " + path);
        }
    }

    private static boolean hasEntry(KeyStore keyStore, boolean certificateEntry) throws KeyStoreException {
        Enumeration<String> aliases = keyStore.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            boolean matches = certificateEntry
                    ? keyStore.isCertificateEntry(alias)
                    : keyStore.isKeyEntry(alias);
            if (matches) {
                return true;
            }
        }
        return false;
    }

    private static Optional<String> nonEmpty(Optional<String> value) {
        return value.filter(s -> !s.isEmpty());
    }
}
