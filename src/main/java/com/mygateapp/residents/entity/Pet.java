package com.mygateapp.residents.entity;

import com.mygateapp.common.AuditedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/** A pet registered to a flat so security can recognise it and the society can keep vaccination records. */
@Entity
@Table(name = "pets")
@Getter
@Setter
public class Pet extends AuditedEntity {

    /** Codes match the Flutter {@code PetSpecies} enum. */
    public enum Species { DOG, CAT, BIRD, RABBIT, OTHER }

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @Column(name = "flat_id", nullable = false)
    private UUID flatId;

    @Column(name = "name", nullable = false, length = 30)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "species", nullable = false, length = 10)
    private Species species;

    @Column(name = "breed", length = 40)
    private String breed;

    /** Last day the anti-rabies vaccination is valid. */
    @Column(name = "vaccinated_until")
    private LocalDate vaccinatedUntil;

    @Column(name = "notes", length = 200)
    private String notes;

    @Column(name = "created_by")
    private UUID createdBy;
}
