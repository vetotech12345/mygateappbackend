package com.mygateapp.safety.entity;

import com.mygateapp.common.GateEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Immutable;

/** Append-only history row (the database forbids UPDATEs on {@code gate_pass_events}). */
@Entity
@Immutable
@Table(name = "gate_pass_events")
@Getter
@Setter
public class GatePassEvent extends GateEvent {

    @Column(name = "gate_pass_id", nullable = false, updatable = false)
    private UUID gatePassId;
}
