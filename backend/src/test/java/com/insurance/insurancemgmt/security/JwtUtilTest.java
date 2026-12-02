package com.insurance.insurancemgmt.security;

import com.insurance.insurancemgmt.user.User;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * SEC-AUTH-002/004 and SRS 23.3 (token contents).
 */
class JwtUtilTest {

    private static final String SECRET = "dGVzdC1vbmx5LWp3dC1zZWNyZXQta2V5LWZvci11bml0LXRlc3RzLTEyMzQ1Njc4OTA=";

    private final JwtUtil jwtUtil = new JwtUtil(SECRET, 60_000);

    private UserPrincipal principal(String email, User.Role role) {
        return new UserPrincipal(42L, email, "$2a$10$hashedpassword", role, true, true, true);
    }

    @Test
    void generatedTokenCarriesIdentityAndRole() {
        String token = jwtUtil.generateToken(principal("alice@example.com", User.Role.CUSTOMER));

        assertThat(jwtUtil.extractUsername(token)).isEqualTo("alice@example.com");
        assertThat(jwtUtil.extractUserId(token)).isEqualTo(42L);
        assertThat(jwtUtil.extractRole(token)).isEqualTo("ROLE_CUSTOMER");
        assertThat(jwtUtil.isTokenExpired(token)).isFalse();
        assertThat(jwtUtil.validateToken(token, principal("alice@example.com", User.Role.CUSTOMER))).isTrue();
    }

    @Test
    void tokenPayloadDoesNotContainPassword() {
        String token = jwtUtil.generateToken(principal("alice@example.com", User.Role.CUSTOMER));
        String payload = new String(Base64.getUrlDecoder().decode(token.split("\\.")[1]));

        assertThat(payload).doesNotContainIgnoringCase("password").doesNotContain("$2a$");
    }

    @Test
    void tokenForAnotherUserDoesNotValidate() {
        String token = jwtUtil.generateToken(principal("alice@example.com", User.Role.CUSTOMER));
        assertThat(jwtUtil.validateToken(token, principal("bob@example.com", User.Role.CUSTOMER))).isFalse();
    }

    @Test
    void expiredTokenIsRejected() {
        JwtUtil shortLived = new JwtUtil(SECRET, -1_000);
        String token = shortLived.generateToken(principal("alice@example.com", User.Role.CUSTOMER));

        assertThatThrownBy(() -> jwtUtil.extractUsername(token)).isInstanceOf(ExpiredJwtException.class);
    }

    @Test
    void tokenSignedWithDifferentKeyIsRejected() {
        String foreign = Jwts.builder()
                .subject("alice@example.com")
                .claims(Map.of("role", "ROLE_ADMIN"))
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(
                        "b3RoZXIta2V5LW90aGVyLWtleS1vdGhlci1rZXktb3RoZXIta2V5LTEyMzQ1Njc4")))
                .compact();

        assertThatThrownBy(() -> jwtUtil.extractUsername(foreign))
                .isInstanceOf(io.jsonwebtoken.security.SignatureException.class);
    }

    @Test
    void tamperedTokenIsRejected() {
        String token = jwtUtil.generateToken(principal("alice@example.com", User.Role.CUSTOMER));
        String tampered = token.substring(0, token.length() - 2) + (token.endsWith("A") ? "BB" : "AA");

        assertThatThrownBy(() -> jwtUtil.extractUsername(tampered)).isInstanceOf(Exception.class);
    }
}
