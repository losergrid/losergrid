package org.losergrid.core.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PasswordHasherTest {

    private final PasswordHasher hasher = new PasswordHasher(1024, 1, 1);

    @Test
    void hashesInPhcFormatAndVerifies() {
        String hash = hasher.hash("correct horse");
        assertThat(hash).startsWith("$argon2id$v=19$m=1024,t=1,p=1$");
        assertThat(hash.split("\\$")).hasSize(6);
        assertThat(hasher.verify("correct horse", hash)).isTrue();
        assertThat(hasher.verify("Correct horse", hash)).isFalse();
        assertThat(hasher.verify("", hash)).isFalse();
    }

    @Test
    void saltsEveryHash() {
        assertThat(hasher.hash("same")).isNotEqualTo(hasher.hash("same"));
    }

    @Test
    void verifyUsesStoredCost() {
        String weak = hasher.hash("pw");
        PasswordHasher stronger = new PasswordHasher(2048, 2, 1);
        assertThat(stronger.verify("pw", weak)).isTrue();
        assertThat(stronger.needsRehash(weak)).isTrue();
        assertThat(hasher.needsRehash(weak)).isFalse();
    }

    @Test
    void knownVector() {
        // Reference hash from the argon2 CLI: echo -n password | argon2 somesalt -id -t 2 -m 16 -p 1 -l 32
        String reference = "$argon2id$v=19$m=65536,t=2,p=1$c29tZXNhbHQ$CTFhFdXPJO1aFaMaO6Mm5c8y7cJHAph8ArZWb2GRPPc";
        assertThat(hasher.verify("password", reference)).isTrue();
        assertThat(hasher.verify("passw0rd", reference)).isFalse();
    }

    @Test
    void malformedHashesNeverMatch() {
        assertThat(hasher.verify("pw", null)).isFalse();
        assertThat(hasher.verify(null, "x")).isFalse();
        assertThat(hasher.verify("pw", "plaintext")).isFalse();
        assertThat(hasher.verify("pw", "$argon2i$v=19$m=1024,t=1,p=1$c2FsdHNhbHQ$aGFzaA")).isFalse();
        assertThat(hasher.verify("pw", "$argon2id$v=19$m=1024,t=1$c2FsdHNhbHQ$aGFzaA")).isFalse();
        assertThat(hasher.verify("pw", "$argon2id$v=19$m=999999999,t=1,p=1$c2FsdHNhbHQ$aGFzaA")).isFalse();
    }

    @Test
    void secureTokens() {
        String a = SecureTokens.generate(32);
        assertThat(a).hasSize(43).doesNotContain("=", "+", "/");
        assertThat(SecureTokens.generate(32)).isNotEqualTo(a);
        assertThat(SecureTokens.sha256Hex("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(SecureTokens.constantTimeEquals("a", "a")).isTrue();
        assertThat(SecureTokens.constantTimeEquals("a", "b")).isFalse();
        assertThat(SecureTokens.constantTimeEquals(null, "b")).isFalse();
    }
}
