package org.losergrid.api.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.time.Duration;
import java.util.Optional;

@ConfigMapping(prefix = "losergrid.auth")
public interface AuthConfig {

    /** Enforces OAuth tokens and RBAC. When false every request is allowed. */
    @WithDefault("true")
    boolean enabled();

    /** Lets anyone create an organization (and its first admin) without a token. */
    @WithDefault("false")
    boolean openRegistration();

    @WithDefault("losergrid")
    String issuer();

    @WithDefault("PT1H")
    Duration accessTokenTtl();

    @WithDefault("P30D")
    Duration refreshTokenTtl();

    /** How long role permissions are cached on each API node. Zero disables the cache. */
    @WithDefault("PT5S")
    Duration permissionCacheTtl();

    Superuser superuser();

    Jwt jwt();

    PasswordHash passwordHash();

    interface Superuser {
        @WithDefault("superuser")
        String username();

        /**
         * Initial password of the system administrator. It is used only when the system
         * administrator does not exist yet; later changes made through the API survive restarts.
         * Without a password, no system administrator is created.
         */
        Optional<String> password();

        /**
         * When true, every startup overwrites the stored password of the system administrator
         * with {@link #password()}. Operator recovery switch; off by default. A WARN is logged
         * each time it overwrites a password.
         */
        @WithDefault("false")
        boolean passwordReset();
    }

    interface Jwt {
        /**
         * PEM (PKCS#8) private key used to sign tokens: Ed25519 (EdDSA) or RSA (RS256).
         * When absent, each node generates a temporary Ed25519 key, so tokens do not survive a
         * restart and are not accepted by other nodes.
         */
        Optional<String> privateKey();

        /** PEM (X.509) public key that matches {@link #privateKey()}. */
        Optional<String> publicKey();
    }

    interface PasswordHash {
        @WithDefault("19456")
        int memoryKib();

        @WithDefault("2")
        int iterations();

        @WithDefault("1")
        int parallelism();
    }
}
