package com.mygateapp.parcels.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Collection codes: 6 digits, the same each time they are shown, different per version, parcel and server. */
class ParcelCodesTest {

    private static final String SECRET = "test-secret-that-is-long-enough-for-hmac-keys";
    private static final UUID PARCEL = UUID.fromString("6f1c2b4e-8a39-4d57-9c1e-2f7b8d3a5e10");

    private final ParcelCodes codes = new ParcelCodes(SECRET);

    @Test
    void aCodeIsSixDigitsAndTheSameEveryTimeItIsShown() {
        String code = codes.codeFor(PARCEL, 1);
        assertThat(code).matches("\\d{6}");
        assertThat(codes.codeFor(PARCEL, 1)).isEqualTo(code);
        assertThat(new ParcelCodes(SECRET).codeFor(PARCEL, 1)).as("after a restart").isEqualTo(code);
    }

    @Test
    void aNewVersionAnotherParcelOrAnotherServerSecretGiveAnotherCode() {
        String code = codes.codeFor(PARCEL, 1);
        assertThat(codes.codeFor(PARCEL, 2)).isNotEqualTo(code);
        assertThat(codes.codeFor(UUID.fromString("0d4e9a7c-1b2f-4c3d-8e5f-6a7b8c9d0e1f"), 1)).isNotEqualTo(code);
        assertThat(new ParcelCodes(SECRET + "-rotated").codeFor(PARCEL, 1)).isNotEqualTo(code);
    }

    @Test
    void onlyTheCurrentCodeMatches() {
        String code = codes.codeFor(PARCEL, 3);
        assertThat(codes.matches(PARCEL, 3, code)).isTrue();
        assertThat(codes.matches(PARCEL, 2, code)).isFalse();
        assertThat(codes.matches(PARCEL, 3, String.format("%06d", (Integer.parseInt(code) + 1) % 1_000_000))).isFalse();
        assertThat(codes.matches(PARCEL, 3, null)).isFalse();
        assertThat(codes.matches(PARCEL, 3, "")).isFalse();
    }

    @Test
    void codesSpreadOverAllSixDigitValuesWithLeadingZerosKept() {
        Set<String> seen = new HashSet<>();
        boolean leadingZero = false;
        for (int i = 0; i < 2000; i++) {
            String code = codes.codeFor(UUID.nameUUIDFromBytes(("parcel-" + i).getBytes()), 1);
            assertThat(code).hasSize(6);
            seen.add(code);
            leadingZero |= code.startsWith("0");
        }
        assertThat(seen).hasSizeGreaterThan(1990);
        assertThat(leadingZero).isTrue();
    }
}
