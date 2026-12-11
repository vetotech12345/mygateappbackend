package com.mygateapp.visitors.service;

import com.mygateapp.common.Hashing;
import com.mygateapp.config.AppProperties;
import com.mygateapp.visitors.entity.Visitor;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The QR code of a resident's pass: {@code SGP1.<pass id>.<signature>}, both parts base64url. The signature is an
 * HMAC of the pass id and its random {@code qr_nonce} under a key derived from the server secret, so a code cannot
 * be guessed, forged or moved to another pass, and the database holds nothing that could be shown at the gate.
 *
 * <p>A valid signature only says which pass was shown. Whether that pass lets anyone in right now (status, window,
 * entries left, nobody inside) is decided by {@link VisitorService} on every scan and again on entry.
 */
@Component
public class VisitorPassCodec {

    static final String PREFIX = "SGP1.";
    private static final int SIGNATURE_BYTES = 16;
    private static final int PART_LENGTH = 22; // 16 bytes in unpadded base64url
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final byte[] key;

    public VisitorPassCodec(AppProperties properties) {
        this.key = Hashing.deriveKey(properties.jwt().secret(), "visitor-pass-qr");
    }

    /** What a scanned code claims: a pass id and its signature (not yet checked). */
    public record Scanned(UUID passId, byte[] signature) {
    }

    /** A new random nonce for a pass (128 bits). */
    public static String newNonce() {
        return Hashing.randomToken(16);
    }

    /** The QR payload of a pass, or {@code null} when it has none (walk-ins, visits, passes from before QR codes). */
    public String encode(Visitor pass) {
        if (pass.getQrNonce() == null || pass.getId() == null) {
            return null;
        }
        return PREFIX + ENCODER.encodeToString(bytes(pass.getId())) + "." + ENCODER.encodeToString(sign(pass));
    }

    /** Parses a scanned payload; empty for anything that is not a SafeGate pass code. */
    public Optional<Scanned> decode(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String value = raw.trim();
        if (!value.startsWith(PREFIX) || value.length() != PREFIX.length() + 2 * PART_LENGTH + 1) {
            return Optional.empty();
        }
        String[] parts = value.substring(PREFIX.length()).split("\\.", -1);
        if (parts.length != 2 || parts[0].length() != PART_LENGTH || parts[1].length() != PART_LENGTH) {
            return Optional.empty();
        }
        try {
            ByteBuffer id = ByteBuffer.wrap(DECODER.decode(parts[0]));
            byte[] signature = DECODER.decode(parts[1]);
            if (id.remaining() != 16 || signature.length != SIGNATURE_BYTES) {
                return Optional.empty();
            }
            // Only the canonical spelling: the last character's unused bits must be zero, so one pass has one code.
            if (!ENCODER.encodeToString(id.array()).equals(parts[0]) || !ENCODER.encodeToString(signature).equals(parts[1])) {
                return Optional.empty();
            }
            return Optional.of(new Scanned(new UUID(id.getLong(), id.getLong()), signature));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Constant-time check that {@code scanned} was issued for this pass and its current nonce. */
    public boolean matches(Visitor pass, Scanned scanned) {
        return pass.getQrNonce() != null && pass.getId().equals(scanned.passId())
                && MessageDigest.isEqual(sign(pass), scanned.signature());
    }

    private byte[] sign(Visitor pass) {
        byte[] mac = Hashing.hmacSha256(key, "visitor-pass|v1|" + pass.getId() + "|" + pass.getQrNonce());
        return Arrays.copyOf(mac, SIGNATURE_BYTES);
    }

    private static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
}
