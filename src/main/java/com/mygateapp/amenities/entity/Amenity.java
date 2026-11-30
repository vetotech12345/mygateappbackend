package com.mygateapp.amenities.entity;

import com.mygateapp.common.TextListConverter;
import com.mygateapp.common.VersionedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/**
 * A bookable society facility (clubhouse, pool, court). A day's slots start at {@code opensAt} and follow each other
 * every {@code slotMinutes}; the last one ends at or before {@code closesAt}, in the society's time zone.
 */
@Entity
@Table(name = "amenities")
@Getter
@Setter
public class Amenity extends VersionedEntity {

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @Column(name = "name", nullable = false, length = 60)
    private String name;

    @Column(name = "description", nullable = false, length = 500)
    private String description = "";

    @Column(name = "location", length = 80)
    private String location;

    @Column(name = "opens_at", nullable = false)
    private LocalTime opensAt;

    @Column(name = "closes_at", nullable = false)
    private LocalTime closesAt;

    @Column(name = "slot_minutes", nullable = false)
    private int slotMinutes;

    @Column(name = "max_guests", nullable = false)
    private int maxGuests;

    @Column(name = "max_advance_days", nullable = false)
    private int maxAdvanceDays;

    @Column(name = "fee", nullable = false, precision = 12, scale = 2)
    private BigDecimal fee = BigDecimal.ZERO;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency = "INR";

    @Column(name = "requires_approval", nullable = false)
    private boolean requiresApproval;

    @Column(name = "cancel_cutoff_minutes", nullable = false)
    private int cancelCutoffMinutes;

    @Convert(converter = TextListConverter.class)
    @Column(name = "rules")
    private List<String> rules = new ArrayList<>();

    @Column(name = "active", nullable = false)
    private boolean active = true;

    /** Start times of the slots of {@code day}, in order. */
    public List<ZonedDateTime> slotStarts(LocalDate day, ZoneId zone) {
        List<ZonedDateTime> starts = new ArrayList<>();
        ZonedDateTime close = day.atTime(closesAt).atZone(zone);
        for (ZonedDateTime start = day.atTime(opensAt).atZone(zone); !start.plusMinutes(slotMinutes).isAfter(close);
             start = start.plusMinutes(slotMinutes)) {
            starts.add(start);
        }
        return starts;
    }
}
