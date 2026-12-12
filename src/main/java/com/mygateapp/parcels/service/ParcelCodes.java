package com.mygateapp.parcels.service;

import com.mygateapp.common.Hashing;
import com.mygateapp.config.AppProperties;
import java.nio.ByteBuffer;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Collection codes of parcels. A code is 6 digits derived from the parcel id and its code version with a key derived
 * from the server secret, so no code is stored and the flat's residents can be shown it again at any time. A new code
 * is a new version; the old one stops working. Changing the server secret ({@code JWT_SECRET}) changes every waiting
 * parcel's code: the app shows the new ones.
 */
@Component
public class ParcelCodes {

    private static final long CODE_SPACE = 1_000_000L;

    private final byte[] key;

    @Autowired
    public ParcelCodes(AppProperties properties) {
        this(properties.jwt().secret());
    }

    ParcelCodes(String masterSecret) {
        this.key = Hashing.deriveKey(masterSecret, "parcel-collection-code");
    }

    public String codeFor(UUID parcelId, int version) {
        long value = ByteBuffer.wrap(Hashing.hmacSha256(key, parcelId + ":" + version), 0, Long.BYTES).getLong();
        return String.format("%06d", Long.remainderUnsigned(value, CODE_SPACE));
    }

    /** Compares in constant time. */
    public boolean matches(UUID parcelId, int version, String code) {
        return code != null && Hashing.constantTimeEquals(codeFor(parcelId, version), code);
    }
}
