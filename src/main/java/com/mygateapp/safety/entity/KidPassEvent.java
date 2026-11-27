package com.mygateapp.safety.entity;

import com.mygateapp.common.GateEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Immutable;

/** Append-only history row (the database forbids UPDATEs on {@code kid_pass_events}). */
@Entity
@Immutable
@Table(name = "kid_pass_events")
@Getter
@Setter
public class KidPassEvent extends GateEvent {

    @Column(name = "kid_pass_id", nullable = false, updatable = false)
    private UUID kidPassId;
}
