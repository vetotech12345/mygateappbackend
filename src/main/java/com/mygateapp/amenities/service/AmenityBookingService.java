package com.mygateapp.amenities.service;

import com.mygateapp.amenities.dto.AmenityDtos;
import com.mygateapp.amenities.entity.Amenity;
import com.mygateapp.amenities.entity.AmenityBooking;
import com.mygateapp.amenities.repository.AmenityBookingRepository;
import com.mygateapp.amenities.repository.AmenityRepository;
import com.mygateapp.common.Ids;
import com.mygateapp.common.Pages;
import com.mygateapp.common.Strings;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.common.dto.Refs;
import com.mygateapp.exception.ApiError;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.flats.entity.Flat;
import com.mygateapp.flats.service.FlatService;
import com.mygateapp.notifications.entity.Notification;
import com.mygateapp.notifications.enums.NotificationType;
import com.mygateapp.notifications.service.NotificationService;
import com.mygateapp.parking.dto.ParkingRefs.Money;
import com.mygateapp.residents.repository.FlatMembershipRepository;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.users.entity.User;
import com.mygateapp.users.repository.UserRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Amenity bookings. Residents book a listed slot for their flat and cancel it before the amenity's cutoff; the society
 * office sees every booking (AMENITY_VIEW) and confirms or rejects the pending ones (AMENITY_APPROVE). Contract: Flutter
 * {@code docs/AMENITY_BILLING_API.md} "Amenities".
 */
@Service
public class AmenityBookingService {

    /** Most upcoming (pending or confirmed) bookings one flat may hold for the same amenity. */
    static final int MAX_UPCOMING_PER_FLAT = 2;
    static final int NOTE_MAX_LENGTH = 200;
    private static final DateTimeFormatter SLOT_TIME = DateTimeFormatter.ofPattern("EEE d MMM, h:mm a", Locale.ENGLISH);

    private final AmenityBookingRepository bookings;
    private final AmenityRepository amenities;
    private final AmenityService amenityService;
    private final FlatService flats;
    private final FlatMembershipRepository flatMemberships;
    private final UserRepository users;
    private final NotificationService notifications;
    private final AccessService access;
    private final Clock clock;

    public AmenityBookingService(AmenityBookingRepository bookings, AmenityRepository amenities,
                                 AmenityService amenityService, FlatService flats,
                                 FlatMembershipRepository flatMemberships, UserRepository users,
                                 NotificationService notifications, AccessService access, Clock clock) {
        this.bookings = bookings;
        this.amenities = amenities;
        this.amenityService = amenityService;
        this.flats = flats;
        this.flatMemberships = flatMemberships;
        this.users = users;
        this.notifications = notifications;
        this.access = access;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResponse<AmenityDtos.BookingResponse> list(AmenityDtos.BookingScope scope, Integer page, Integer size) {
        UUID societyId = access.currentSocietyId();
        Collection<UUID> flatIds = visibleFlats(societyId);
        boolean restrict = flatIds != null;
        Instant now = clock.instant();
        Page<AmenityBooking> result = scope == AmenityDtos.BookingScope.PAST
                ? bookings.findPast(societyId, restrict, Ids.orNil(flatIds), now, Pages.of(page, size))
                : bookings.findUpcoming(societyId, restrict, Ids.orNil(flatIds), now, Pages.of(page, size));
        return PageResponse.of(result, b -> toResponse(b, now));
    }

    @Transactional(readOnly = true)
    public AmenityDtos.BookingResponse get(UUID id) {
        AmenityBooking booking = bookings.findById(id)
                .orElseThrow(() -> new ApiException(ErrorCode.AMENITY_BOOKING_NOT_FOUND));
        requireVisible(booking);
        return toResponse(booking, clock.instant());
    }

    @Transactional
    public AmenityDtos.BookingResponse create(AmenityDtos.CreateBookingRequest request) {
        access.requireResidentFlat(request.flatId(), Permission.AMENITY_BOOK);
        Flat flat = flats.requireFlat(request.flatId());
        Amenity amenity = amenities.findByIdForUpdate(request.amenityId())
                .filter(a -> a.getSocietyId().equals(flat.getSocietyId()))
                .orElseThrow(() -> new ApiException(ErrorCode.AMENITY_NOT_FOUND));
        if (!amenity.isActive()) {
            throw new ApiException(ErrorCode.AMENITY_CLOSED, amenity.getName() + " is closed for bookings right now.");
        }
        Instant now = clock.instant();
        String note = Strings.trimToNull(request.note());
        validate(amenity, request, note, now);
        if (bookings.isSlotHeld(amenity.getId(), request.startsAt())) {
            throw new ApiException(ErrorCode.AMENITY_SLOT_TAKEN);
        }
        if (bookings.countUpcoming(amenity.getId(), flat.getId(), now) >= MAX_UPCOMING_PER_FLAT) {
            throw new ApiException(ErrorCode.AMENITY_BOOKING_LIMIT, "Your flat already has " + MAX_UPCOMING_PER_FLAT
                    + " upcoming bookings for " + amenity.getName() + ".");
        }

        AmenityBooking booking = new AmenityBooking();
        booking.setSocietyId(flat.getSocietyId());
        booking.setAmenity(amenity);
        booking.setFlat(flat);
        booking.setStartsAt(request.startsAt());
        booking.setEndsAt(request.endsAt());
        booking.setGuests(request.guests());
        booking.setFee(amenity.getFee());
        booking.setCurrency(amenity.getCurrency());
        booking.setCancelCutoffMinutes(amenity.getCancelCutoffMinutes());
        booking.setNote(note);
        booking.setBookedBy(currentUser());
        if (amenity.isRequiresApproval()) {
            booking.setStatus(AmenityBooking.Status.PENDING);
        } else {
            booking.setStatus(AmenityBooking.Status.CONFIRMED);
            booking.setDecidedAt(now);
        }
        // Flushed so the insert sets createdAt before the response is built; the app requires it.
        bookings.saveAndFlush(booking);
        return toResponse(booking, now);
    }

    @Transactional
    public AmenityDtos.BookingResponse cancel(UUID id) {
        AmenityBooking booking = lock(id);
        access.requireResidentFlat(booking.getFlat().getId(), Permission.AMENITY_BOOK);
        Instant now = clock.instant();
        if (!booking.isActive()) {
            throw new ApiException(ErrorCode.AMENITY_BOOKING_NOT_CANCELLABLE, booking.getStatus() == AmenityBooking.Status.CANCELLED
                    ? "This booking is already cancelled." : "This booking was rejected by the society office.");
        }
        if (!now.isBefore(booking.cancelDeadline())) {
            throw new ApiException(ErrorCode.AMENITY_BOOKING_NOT_CANCELLABLE, "Bookings of " + booking.getAmenity().getName()
                    + " can be cancelled up to " + cutoffText(booking.getCancelCutoffMinutes()) + " before the start.");
        }
        booking.setStatus(AmenityBooking.Status.CANCELLED);
        booking.setCancelledAt(now);
        booking.setCancelledBy(access.currentUserId());
        bookings.saveAndFlush(booking);
        return toResponse(booking, now);
    }

    /** Society office: confirm a pending booking whose slot has not started. Tells the flat (AMENITY_BOOKING). */
    @Transactional
    public AmenityDtos.BookingResponse approve(UUID id) {
        AmenityBooking booking = lockPendingForOffice(id);
        Instant now = clock.instant();
        if (!booking.getStartsAt().isAfter(now)) {
            throw new ApiException(ErrorCode.AMENITY_BOOKING_NOT_PENDING, "This slot has already started.");
        }
        booking.setStatus(AmenityBooking.Status.CONFIRMED);
        decided(booking, now);
        notifyFlat(booking, booking.getAmenity().getName() + " booking confirmed",
                slotText(booking) + ". Enjoy!");
        return toResponse(booking, now);
    }

    /** Society office: reject a pending booking with a reason. Tells the flat (AMENITY_BOOKING). */
    @Transactional
    public AmenityDtos.BookingResponse reject(UUID id, AmenityDtos.RejectRequest request) {
        AmenityBooking booking = lockPendingForOffice(id);
        Instant now = clock.instant();
        String reason = request.reason().trim();
        booking.setStatus(AmenityBooking.Status.REJECTED);
        booking.setRejectionReason(reason);
        decided(booking, now);
        notifyFlat(booking, booking.getAmenity().getName() + " booking not approved",
                slotText(booking) + ". Reason: " + reason);
        return toResponse(booking, now);
    }

    // ------------------------------------------------------------------ helpers

    /** The rules the app also checks ({@code validateAmenityBooking}); all failing fields are reported at once. */
    private void validate(Amenity amenity, AmenityDtos.CreateBookingRequest request, String note, Instant now) {
        List<ApiError.FieldViolation> errors = new ArrayList<>();
        ZoneId zone = amenityService.zone(amenity.getSocietyId());
        ZonedDateTime start = request.startsAt().atZone(zone);
        LocalDate today = now.atZone(zone).toLocalDate();
        if (!request.startsAt().isAfter(now)) {
            errors.add(violation("startsAt", "Pick a slot that has not started yet."));
        } else if (start.toLocalDate().isAfter(today.plusDays(amenity.getMaxAdvanceDays()))) {
            errors.add(violation("startsAt", amenity.getMaxAdvanceDays() == 0
                    ? amenity.getName() + " can only be booked for today."
                    : amenity.getName() + " can be booked up to " + amenity.getMaxAdvanceDays() + " days ahead."));
        } else if (amenity.slotStarts(start.toLocalDate(), zone).stream().noneMatch(s -> s.toInstant().equals(request.startsAt()))
                || !request.endsAt().equals(request.startsAt().plus(Duration.ofMinutes(amenity.getSlotMinutes())))) {
            errors.add(violation("startsAt", "Pick one of the listed slots."));
        }
        if (request.guests() < 1 || request.guests() > amenity.getMaxGuests()) {
            errors.add(violation("guests", "Choose 1 to " + amenity.getMaxGuests() + " people."));
        }
        if (note != null && note.length() > NOTE_MAX_LENGTH) {
            errors.add(violation("note", "Keep the note under " + NOTE_MAX_LENGTH + " characters."));
        }
        if (!errors.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, errors.getFirst().message(), errors);
        }
    }

    private static ApiError.FieldViolation violation(String field, String message) {
        return new ApiError.FieldViolation(field, message);
    }

    /** Null for the society office (every flat), else the caller's flats in the society. */
    private Collection<UUID> visibleFlats(UUID societyId) {
        if (access.hasPermission(societyId, Permission.AMENITY_VIEW)) {
            return null;
        }
        access.require(societyId, Permission.AMENITY_BOOK);
        return access.access().flatIdsIn(societyId);
    }

    private void requireVisible(AmenityBooking booking) {
        access.ensureInScope(booking.getSocietyId(), ErrorCode.AMENITY_BOOKING_NOT_FOUND);
        if (access.hasPermission(booking.getSocietyId(), Permission.AMENITY_VIEW)) {
            return;
        }
        if (!access.isResidentOf(booking.getFlat().getId())) {
            throw new ApiException(ErrorCode.ACCESS_DENIED, "This booking belongs to another flat.");
        }
        access.requireResidentFlat(booking.getFlat().getId(), Permission.AMENITY_BOOK);
    }

    private AmenityBooking lock(UUID id) {
        AmenityBooking booking = bookings.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(ErrorCode.AMENITY_BOOKING_NOT_FOUND));
        access.ensureInScope(booking.getSocietyId(), ErrorCode.AMENITY_BOOKING_NOT_FOUND);
        return booking;
    }

    private AmenityBooking lockPendingForOffice(UUID id) {
        AmenityBooking booking = lock(id);
        access.require(booking.getSocietyId(), Permission.AMENITY_APPROVE);
        if (booking.getStatus() != AmenityBooking.Status.PENDING) {
            throw new ApiException(ErrorCode.AMENITY_BOOKING_NOT_PENDING);
        }
        return booking;
    }

    private void decided(AmenityBooking booking, Instant now) {
        booking.setDecidedAt(now);
        booking.setDecidedBy(access.currentUserId());
        bookings.saveAndFlush(booking);
    }

    private void notifyFlat(AmenityBooking booking, String title, String body) {
        notifications.notifyUsers(flatMemberships.findActiveResidentUserIds(List.of(booking.getFlat().getId())),
                booking.getSocietyId(), NotificationType.AMENITY_BOOKING, title, body,
                Notification.ReferenceType.AMENITY_BOOKING, booking.getId());
    }

    /** "Sat 6 Dec, 6:00 PM" in the society's time zone. */
    private String slotText(AmenityBooking booking) {
        return SLOT_TIME.format(booking.getStartsAt().atZone(amenityService.zone(booking.getSocietyId())));
    }

    private static String cutoffText(int minutes) {
        if (minutes % 1440 == 0) {
            int days = minutes / 1440;
            return days == 1 ? "1 day" : days + " days";
        }
        if (minutes % 60 == 0) {
            int hours = minutes / 60;
            return hours == 1 ? "1 hour" : hours + " hours";
        }
        return minutes + " minutes";
    }

    private User currentUser() {
        return users.findById(access.currentUserId()).orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
    }

    private static AmenityDtos.BookingResponse toResponse(AmenityBooking b, Instant now) {
        User bookedBy = b.getBookedBy();
        return new AmenityDtos.BookingResponse(b.getId(), AmenityService.toRef(b), b.getFlat().toRef(), b.getStartsAt(),
                b.getEndsAt(), b.getGuests(), b.statusAt(now), Money.of(b.getFee(), b.getCurrency()),
                b.getCancelCutoffMinutes(), b.getNote(), b.getRejectionReason(),
                new Refs.UserRef(bookedBy.getId(), bookedBy.displayName()), b.getCreatedAt());
    }
}
