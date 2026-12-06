package com.rockfort.fulfillment.webhook;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

/**
 * WEBHOOK SIGNATURES (same scheme as Stripe/GitHub style webhooks).
 * <pre>
 *   X-Webhook-Timestamp: 1765000000
 *   X-Webhook-Signature: sha256=hex( HMAC-SHA256(secret, timestamp + "." + rawBody) )
 * </pre>
 * <ul>
 *   <li>HMAC with a shared secret proves the request comes from the provider and the body was not
 *       modified – anyone can reach the URL, only the provider knows the secret.</li>
 *   <li>The timestamp is part of the signed data and must be recent (5 min), so a captured
 *       request cannot be replayed days later.</li>
 *   <li>Comparison is constant-time ({@link MessageDigest#isEqual}) so response timing does not
 *       leak how many characters of a forged signature were right.</li>
 *   <li>We sign the RAW bytes – re-serialising JSON could change whitespace/key order.</li>
 * </ul>
 */
public final class WebhookSignature {

    public static final String H_TIMESTAMP = "X-Webhook-Timestamp";
    public static final String H_SIGNATURE = "X-Webhook-Signature";

    private WebhookSignature() {
    }

    public static String sign(String secret, long timestamp, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC failure", e);
        }
    }

    public static boolean verify(String secret, String timestampHeader, String signatureHeader, byte[] body,
                                 Duration tolerance) {
        if (timestampHeader == null || signatureHeader == null) {
            return false;
        }
        long timestamp;
        try {
            timestamp = Long.parseLong(timestampHeader.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        long age = Math.abs(Instant.now().getEpochSecond() - timestamp);
        if (age > tolerance.toSeconds()) {
            return false; // too old (replay) or clock far off
        }
        byte[] expected = sign(secret, timestamp, body).getBytes(StandardCharsets.UTF_8);
        byte[] actual = signatureHeader.trim().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, actual);
    }
}
