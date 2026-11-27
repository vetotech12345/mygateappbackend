package com.mygateapp.residents.entity;

import java.util.Locale;

/** How a family member is related to the flat's residents. Codes match the Flutter {@code FamilyRelation} enum. */
public enum FamilyRelation {
    SPOUSE("Spouse"),
    SON("Son"),
    DAUGHTER("Daughter"),
    FATHER("Father"),
    MOTHER("Mother"),
    BROTHER("Brother"),
    SISTER("Sister"),
    GRANDPARENT("Grandparent"),
    IN_LAW("In-law"),
    RELATIVE("Relative"),
    OTHER("Other");

    private final String label;

    FamilyRelation(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** Accepts a code ({@code IN_LAW}) or a label ({@code In-law}); anything else is {@link #OTHER}. */
    public static FamilyRelation parse(String value) {
        if (value == null || value.isBlank()) {
            return OTHER;
        }
        String normalized = value.trim().replace('-', '_').replace(' ', '_').toUpperCase(Locale.ROOT);
        for (FamilyRelation relation : values()) {
            if (relation.name().equals(normalized)) {
                return relation;
            }
        }
        return switch (normalized) {
            case "WIFE", "HUSBAND" -> SPOUSE;
            case "GRANDFATHER", "GRANDMOTHER" -> GRANDPARENT;
            case "INLAW" -> IN_LAW;
            default -> OTHER;
        };
    }
}
