package com.rockfort.fulfillment.security;

import com.rockfort.fulfillment.identity.ApiClient;
import com.rockfort.fulfillment.identity.ApiClientRepository;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * API keys for machine clients (sales channels).
 * <p>
 * A key is 32 random bytes, so a fast SHA-256 hash is enough (BCrypt's slowness is
 * only needed for low-entropy human passwords). We look the client up by that hash.
 */
@Service
public class ApiKeyService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String PREFIX = "fk_";

    private final ApiClientRepository clients;

    public ApiKeyService(ApiClientRepository clients) {
        this.clients = clients;
    }

    public AuthPrincipal authenticate(String rawKey) {
        ApiClient c = clients.findByKeyHashAndEnabledTrue(sha256(rawKey))
                .orElseThrow(() -> new BadCredentialsException("Invalid API key"));
        return new AuthPrincipal(c.getId(), c.getName(), Role.API_CLIENT,
                c.getOrganizationId(), null, c.getChannel());
    }

    /** New random key, e.g. {@code fk_Q2x...}. Returned to the caller once, never stored in plain text. */
    public String generateKey() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
