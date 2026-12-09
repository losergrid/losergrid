package org.losergrid.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.losergrid.core.exception.UnauthorizedException;

class JwtServiceTest {

    private final JwtService jwt = JwtService.ephemeral("losergrid");

    @Test
    void issuesAndVerifiesUserToken() {
        UUID app = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        JwtService.Issued issued = jwt.issue(Principal.Type.USER, user.toString(), "dave", "acme", app,
                false, Duration.ofMinutes(5));

        Principal p = jwt.verify(issued.token());
        assertThat(p.type()).isEqualTo(Principal.Type.USER);
        assertThat(p.userId()).isEqualTo(user);
        assertThat(p.username()).isEqualTo("dave");
        assertThat(p.orgName()).isEqualTo("acme");
        assertThat(p.appId()).isEqualTo(app);
        assertThat(p.sysadmin()).isFalse();
        assertThat(p.jti()).isEqualTo(issued.jti());
        assertThat(jwt.algorithm()).isEqualTo("EdDSA");
    }

    @Test
    void sessionVersionRoundTripsAndDefaultsToZero() {
        String id = UUID.randomUUID().toString();
        Principal withVersion = jwt.verify(jwt.issue(Principal.Type.ADMIN, id, "root", null, null, false,
                Duration.ofMinutes(5), 1_700_000_000_123L).token());
        assertThat(withVersion.sessionVersion()).isEqualTo(1_700_000_000_123L);

        Principal without = jwt.verify(jwt.issue(Principal.Type.ADMIN, id, "root", null, null, false,
                Duration.ofMinutes(5)).token());
        assertThat(without.sessionVersion()).isZero();
    }

    @Test
    void sysadminClaim() {
        String token = jwt.issue(Principal.Type.ADMIN, UUID.randomUUID().toString(), "root", null, null,
                true, Duration.ofMinutes(5)).token();
        Principal p = jwt.verify(token);
        assertThat(p.type()).isEqualTo(Principal.Type.ADMIN);
        assertThat(p.sysadmin()).isTrue();
        assertThat(p.appId()).isNull();
    }

    @Test
    void rejectsExpiredToken() {
        String token = jwt.issue(Principal.Type.ADMIN, "s", "a", null, null, false, Duration.ofMinutes(-5)).token();
        assertThatThrownBy(() -> jwt.verify(token))
                .isInstanceOf(UnauthorizedException.class)
                .extracting("errorCode").isEqualTo("expired_token");
    }

    @Test
    void rejectsTokenFromAnotherKeyOrIssuer() {
        String foreign = JwtService.ephemeral("losergrid")
                .issue(Principal.Type.ADMIN, "s", "a", null, null, true, Duration.ofMinutes(5)).token();
        assertThatThrownBy(() -> jwt.verify(foreign)).isInstanceOf(UnauthorizedException.class);

        String otherIssuer = JwtService.ephemeral("evil")
                .issue(Principal.Type.ADMIN, "s", "a", null, null, true, Duration.ofMinutes(5)).token();
        assertThatThrownBy(() -> jwt.verify(otherIssuer)).isInstanceOf(UnauthorizedException.class);
    }

    @Test
    void rejectsTamperedAndUnsignedTokens() {
        String token = jwt.issue(Principal.Type.USER, UUID.randomUUID().toString(), "dave", "acme",
                UUID.randomUUID(), false, Duration.ofMinutes(5)).token();
        String[] parts = token.split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                .replace("\"user\"", "\"admin\"");
        String tampered = parts[0] + "." + b64(payload) + "." + parts[2];
        assertThatThrownBy(() -> jwt.verify(tampered)).isInstanceOf(UnauthorizedException.class);

        String none = b64("{\"alg\":\"none\"}") + "." + parts[1] + ".";
        assertThatThrownBy(() -> jwt.verify(none)).isInstanceOf(UnauthorizedException.class);
        assertThatThrownBy(() -> jwt.verify("garbage")).isInstanceOf(UnauthorizedException.class);
    }

    @Test
    void loadsRsaKeysFromPem() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair kp = gen.generateKeyPair();
        JwtService rsa = JwtService.fromPem("losergrid",
                pem("PRIVATE KEY", kp.getPrivate().getEncoded()),
                pem("PUBLIC KEY", kp.getPublic().getEncoded()));
        assertThat(rsa.algorithm()).isEqualTo("RS256");
        String token = rsa.issue(Principal.Type.CLIENT, "client1", null, "acme", null, false,
                Duration.ofMinutes(1)).token();
        assertThat(rsa.verify(token).orgName()).isEqualTo("acme");
    }

    @Test
    void loadsEd25519KeysFromPem() throws Exception {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        JwtService ed = JwtService.fromPem("losergrid",
                pem("PRIVATE KEY", kp.getPrivate().getEncoded()),
                pem("PUBLIC KEY", kp.getPublic().getEncoded()));
        assertThat(ed.algorithm()).isEqualTo("EdDSA");
        String token = ed.issue(Principal.Type.CLIENT, "c", null, "acme", null, false, Duration.ofMinutes(1)).token();
        assertThat(ed.verify(token).subjectId()).isEqualTo("c");
    }

    private static String b64(String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8)).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }
}
