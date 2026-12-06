package com.rockfort.fulfillment.security;

import com.rockfort.fulfillment.identity.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

/**
 * Issues and verifies JWT access tokens (HMAC-SHA256).
 * <p>
 * The token carries everything needed to authorize a request (user id, role, org,
 * warehouse) so verifying it needs no database or session lookup – any API
 * replica can verify any token as long as they share the secret.
 */
@Service
public class JwtService {

    private final SecretKey key;
    private final SecurityProperties props;

    public JwtService(SecurityProperties props) {
        // hmacShaKeyFor refuses keys shorter than 256 bit -> weak secrets fail at startup
        this.key = Keys.hmacShaKeyFor(props.jwtSecret().getBytes(StandardCharsets.UTF_8));
        this.props = props;
    }

    public String issue(User user) {
        Instant now = Instant.now();
        var builder = Jwts.builder()
                .issuer(props.jwtIssuer())
                .subject(user.getId().toString())
                .claim("email", user.getEmail())
                .claim("role", user.getRole().name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(props.jwtTtl())));
        if (user.getOrganizationId() != null) builder.claim("org", user.getOrganizationId().toString());
        if (user.getWarehouseId() != null) builder.claim("wh", user.getWarehouseId().toString());
        return builder.signWith(key).compact();
    }

    /** Verifies signature, issuer and expiry; throws {@link BadCredentialsException} otherwise. */
    public AuthPrincipal parse(String token) {
        try {
            Claims c = Jwts.parser()
                    .verifyWith(key)
                    .requireIssuer(props.jwtIssuer())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            return new AuthPrincipal(
                    UUID.fromString(c.getSubject()),
                    c.get("email", String.class),
                    Role.valueOf(c.get("role", String.class)),
                    uuidOrNull(c.get("org", String.class)),
                    uuidOrNull(c.get("wh", String.class)),
                    null);
        } catch (JwtException | IllegalArgumentException e) {
            throw new BadCredentialsException("Invalid or expired token");
        }
    }

    public long ttlSeconds() {
        return props.jwtTtl().toSeconds();
    }

    private static UUID uuidOrNull(String s) {
        return s == null ? null : UUID.fromString(s);
    }
}
