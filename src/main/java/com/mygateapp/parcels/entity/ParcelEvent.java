package com.mygateapp.parcels.entity;

import com.mygateapp.common.GateEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Immutable;

/** One step in a parcel's history (append-only, V26). Titles and descriptions never name the person who collected. */
@Entity
@Immutable
@Table(name = "parcel_events")
@Getter
@Setter
public class ParcelEvent extends GateEvent {

    @Column(name = "parcel_id", nullable = false, updatable = false)
    private UUID parcelId;
}
