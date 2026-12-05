package com.mygateapp.amenities.service;

import com.mygateapp.amenities.dto.AmenityDtos;
import com.mygateapp.amenities.entity.Amenity;
import com.mygateapp.amenities.entity.AmenityBooking;
import com.mygateapp.amenities.repository.AmenityBookingRepository;
import com.mygateapp.amenities.repository.AmenityRepository;
import com.mygateapp.common.Strings;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.parking.dto.ParkingRefs.Money;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.society.entity.Society;
import com.mygateapp.society.repository.SocietyRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Amenities of a society and their slots. Residents and the amenity office read them; AMENITY_MANAGE creates and changes
 * them. Contract: Flutter {@code docs/AMENITY_BILLING_API.md} "Amenities".
 */
@Service
public class AmenityService {

    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Kolkata");

    private final AmenityRepository amenities;
    private final AmenityBookingRepository bookings;
    private final SocietyRepository societies;
    private final AccessService access;
    private final Clock clock;

    public AmenityService(AmenityRepository amenities, AmenityBookingRepository bookings, SocietyRepository societies,
                          AccessService access, Clock clock) {
        this.amenities = amenities;
        this.bookings = bookings;
        this.societies = societies;
        this.access = access;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<AmenityDtos.AmenityResponse> list() {
        UUID societyId = access.currentSocietyId();
        requireViewer(societyId);
        return amenities.findBySociety(societyId).stream().map(AmenityService::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public AmenityDtos.AmenityResponse get(UUID id) {
        return toResponse(requireVisible(id));
    }

    /**
     * Slots of {@code date} (society calendar day). A slot is unavailable when it is held by a pending or confirmed
     * booking, has started, is outside {@code maxAdvanceDays}, or the amenity is closed.
     */
    @Transactional(readOnly = true)
    public List<AmenityDtos.SlotResponse> slots(UUID amenityId, LocalDate date) {
        Amenity amenity = requireVisible(amenityId);
        ZoneId zone = zone(amenity.getSocietyId());
        Instant now = clock.instant();
        LocalDate today = now.atZone(zone).toLocalDate();
        boolean bookableDay = amenity.isActive() && !date.isBefore(today)
                && !date.isAfter(today.plusDays(amenity.getMaxAdvanceDays()));

        List<ZonedDateTime> starts = amenity.slotStarts(date, zone);
        Map<Instant, UUID> holders = new HashMap<>();
        if (!starts.isEmpty()) {
            Instant from = starts.getFirst().toInstant();
            Instant to = starts.getLast().toInstant().plusSeconds(1);
            bookings.findHeld(amenity.getId(), from, to).forEach(b -> holders.put(b.getStartsAt(), b.getFlat().getId()));
        }
        Set<UUID> myFlats = access.access().flatIdsIn(amenity.getSocietyId());
        return starts.stream().map(start -> {
            Instant startsAt = start.toInstant();
            UUID holder = holders.get(startsAt);
            boolean mine = holder != null && myFlats.contains(holder);
            boolean available = bookableDay && holder == null && startsAt.isAfter(now);
            return new AmenityDtos.SlotResponse(startsAt, start.plusMinutes(amenity.getSlotMinutes()).toInstant(),
                    available, mine);
        }).toList();
    }

    @Transactional
    public AmenityDtos.AmenityResponse create(AmenityDtos.AmenityRequest request) {
        UUID societyId = access.currentSocietyId();
        access.require(societyId, Permission.AMENITY_MANAGE);
        String name = request.name().trim();
        if (amenities.existsBySocietyIdAndNameIgnoreCase(societyId, name)) {
            throw new ApiException(ErrorCode.AMENITY_NAME_TAKEN);
        }
        Amenity amenity = new Amenity();
        amenity.setSocietyId(societyId);
        apply(amenity, request, name);
        amenities.saveAndFlush(amenity);
        return toResponse(amenity);
    }

    /** Replaces the amenity's settings. Existing bookings keep their slot, fee and cancellation cutoff. */
    @Transactional
    public AmenityDtos.AmenityResponse update(UUID id, AmenityDtos.AmenityRequest request) {
        Amenity amenity = amenities.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.AMENITY_NOT_FOUND));
        access.ensureInScope(amenity.getSocietyId(), ErrorCode.AMENITY_NOT_FOUND);
        access.require(amenity.getSocietyId(), Permission.AMENITY_MANAGE);
        String name = request.name().trim();
        if (amenities.existsBySocietyIdAndNameIgnoreCaseAndIdNot(amenity.getSocietyId(), name, amenity.getId())) {
            throw new ApiException(ErrorCode.AMENITY_NAME_TAKEN);
        }
        apply(amenity, request, name);
        amenities.saveAndFlush(amenity);
        return toResponse(amenity);
    }

    // ------------------------------------------------------------------ helpers

    /** Residents of the society (AMENITY_BOOK) and staff holding any amenity permission. */
    void requireViewer(UUID societyId) {
        if (!access.hasAnyPermission(societyId, Permission.AMENITY_VIEW, Permission.AMENITY_APPROVE,
                Permission.AMENITY_MANAGE)) {
            access.require(societyId, Permission.AMENITY_BOOK);
        }
    }

    Amenity requireVisible(UUID id) {
        Amenity amenity = amenities.findById(id).orElseThrow(() -> new ApiException(ErrorCode.AMENITY_NOT_FOUND));
        access.ensureInScope(amenity.getSocietyId(), ErrorCode.AMENITY_NOT_FOUND);
        requireViewer(amenity.getSocietyId());
        return amenity;
    }

    ZoneId zone(UUID societyId) {
        return societies.findById(societyId).map(Society::zoneId).orElse(DEFAULT_ZONE);
    }

    private static void apply(Amenity amenity, AmenityDtos.AmenityRequest request, String name) {
        if (!request.closesAt().isAfter(request.opensAt())) {
            throw ApiException.field("closesAt", "The closing time must be after the opening time");
        }
        if (request.opensAt().plusMinutes(request.slotMinutes()).isAfter(request.closesAt())
                || request.opensAt().plusMinutes(request.slotMinutes()).isBefore(request.opensAt())) {
            throw ApiException.field("slotMinutes", "At least one slot must fit between opening and closing");
        }
        amenity.setName(name);
        amenity.setDescription(request.description() == null ? "" : request.description().trim());
        amenity.setLocation(Strings.trimToNull(request.location()));
        amenity.setOpensAt(request.opensAt());
        amenity.setClosesAt(request.closesAt());
        amenity.setSlotMinutes(request.slotMinutes());
        amenity.setMaxGuests(request.maxGuests());
        amenity.setMaxAdvanceDays(request.maxAdvanceDays());
        amenity.setFee(Money.scale(request.fee() == null ? BigDecimal.ZERO : request.fee()));
        amenity.setRequiresApproval(Boolean.TRUE.equals(request.requiresApproval()));
        amenity.setCancelCutoffMinutes(request.cancelCutoffMinutes() == null ? 120 : request.cancelCutoffMinutes());
        amenity.setRules(request.rules() == null ? List.of() : request.rules().stream().map(String::trim).toList());
        amenity.setActive(request.active() == null || request.active());
    }

    static AmenityDtos.AmenityResponse toResponse(Amenity a) {
        return new AmenityDtos.AmenityResponse(a.getId(), a.getName(), a.getDescription(), a.getLocation(), a.getOpensAt(),
                a.getClosesAt(), a.getSlotMinutes(), a.getMaxGuests(), a.getMaxAdvanceDays(),
                Money.of(a.getFee(), a.getCurrency()), a.isRequiresApproval(), a.getCancelCutoffMinutes(), a.getRules(),
                a.isActive());
    }

    static AmenityDtos.AmenityRef toRef(AmenityBooking booking) {
        return new AmenityDtos.AmenityRef(booking.getAmenity().getId(), booking.getAmenity().getName());
    }
}
