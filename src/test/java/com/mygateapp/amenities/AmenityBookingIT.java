package com.mygateapp.amenities;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.MutableClock;
import com.mygateapp.support.World;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** Amenities, slots and bookings with the JSON shapes the Flutter app parses (docs/AMENITY_BILLING_API.md). */
class AmenityBookingIT extends IntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Autowired
    MutableClock clock;

    World world;
    LocalDate tomorrow;

    @BeforeEach
    void setUp() throws Exception {
        world = worlds().build("Amenity Society");
        tomorrow = clock.instant().atZone(IST).toLocalDate().plusDays(1);
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    private Map<String, Object> clubhouse() {
        Map<String, Object> request = new HashMap<>();
        request.put("name", "Clubhouse hall");
        request.put("description", "Air-conditioned hall with a pantry.");
        request.put("location", "Tower C, ground floor");
        request.put("opensAt", "09:00");
        request.put("closesAt", "21:00");
        request.put("slotMinutes", 180);
        request.put("maxGuests", 60);
        request.put("maxAdvanceDays", 30);
        request.put("fee", "1500");
        request.put("requiresApproval", true);
        request.put("cancelCutoffMinutes", 1440);
        request.put("rules", List.of("No loud music after 10 PM"));
        return request;
    }

    private Map<String, Object> pool() {
        Map<String, Object> request = new HashMap<>();
        request.put("name", "Swimming pool");
        request.put("opensAt", "06:00");
        request.put("closesAt", "20:00");
        request.put("slotMinutes", 60);
        request.put("maxGuests", 4);
        request.put("maxAdvanceDays", 2);
        request.put("cancelCutoffMinutes", 60);
        return request;
    }

    private String create(Map<String, Object> amenity) throws Exception {
        return sendOk("POST", "/api/v1/amenities", amenity, world.adminToken()).get("id").asString();
    }

    private Instant at(LocalDate day, int hour) {
        return day.atTime(hour, 0).atZone(IST).toInstant();
    }

    private Map<String, Object> booking(String amenityId, Object flatId, Instant start, int minutes, int guests) {
        return Map.of("amenityId", amenityId, "flatId", flatId, "startsAt", start.toString(),
                "endsAt", start.plus(Duration.ofMinutes(minutes)).toString(), "guests", guests);
    }

    private List<String> notificationTypes(String token) throws Exception {
        JsonNode page = sendOk("GET", "/api/v1/notifications?size=50", null, token);
        return StreamSupport.stream(page.get("content").spliterator(), false).map(n -> n.get("type").asString()).toList();
    }

    @Test
    void residentBooksASlotAndTheOfficeConfirmsIt() throws Exception {
        String hall = create(clubhouse());

        JsonNode list = sendOk("GET", "/api/v1/amenities", null, world.resident101Token());
        assertThat(list).hasSize(1);
        JsonNode amenity = list.get(0);
        assertThat(amenity.get("fee").get("amount").asString()).isEqualTo("1500.00");
        assertThat(amenity.get("fee").get("currency").asString()).isEqualTo("INR");
        assertThat(amenity.get("slotMinutes").asInt()).isEqualTo(180);
        assertThat(amenity.get("requiresApproval").asBoolean()).isTrue();
        assertThat(amenity.get("cancelCutoffMinutes").asInt()).isEqualTo(1440);
        assertThat(amenity.get("rules").get(0).asString()).isEqualTo("No loud music after 10 PM");
        assertThat(amenity.get("active").asBoolean()).isTrue();

        JsonNode slots = sendOk("GET", "/api/v1/amenities/" + hall + "/slots?date=" + tomorrow, null, world.resident101Token());
        assertThat(slots).hasSize(4);
        assertThat(slots.get(0).get("startsAt").asString()).isEqualTo(at(tomorrow, 9).toString());
        assertThat(slots.get(3).get("endsAt").asString()).isEqualTo(at(tomorrow, 21).toString());
        slots.forEach(s -> assertThat(s.get("available").asBoolean()).isTrue());

        JsonNode booked = sendOk("POST", "/api/v1/amenity-bookings",
                Map.of("amenityId", hall, "flatId", world.flat101(), "startsAt", at(tomorrow, 12).toString(),
                        "endsAt", at(tomorrow, 15).toString(), "guests", 25, "note", "  Birthday party "),
                world.resident101Token());
        String bookingId = booked.get("id").asString();
        assertThat(booked.get("status").asString()).isEqualTo("PENDING");
        assertThat(booked.get("amenity").get("name").asString()).isEqualTo("Clubhouse hall");
        assertThat(booked.get("flat").get("tower").asString()).isEqualTo("A");
        assertThat(booked.get("flat").get("number").asString()).isEqualTo("101");
        assertThat(booked.get("fee").get("amount").asString()).isEqualTo("1500.00");
        assertThat(booked.get("cancelCutoffMinutes").asInt()).isEqualTo(1440);
        assertThat(booked.get("note").asString()).isEqualTo("Birthday party");
        assertThat(booked.get("bookedBy").get("name").asString()).isEqualTo("Aarav Mehta");
        assertThat(booked.get("createdAt").isNull()).isFalse();

        JsonNode mine = sendOk("GET", "/api/v1/amenities/" + hall + "/slots?date=" + tomorrow, null, world.resident101Token());
        assertThat(mine.get(1).get("bookedByMe").asBoolean()).isTrue();
        assertThat(mine.get(1).get("available").asBoolean()).isFalse();
        JsonNode theirs = sendOk("GET", "/api/v1/amenities/" + hall + "/slots?date=" + tomorrow, null, world.resident102Token());
        assertThat(theirs.get(1).get("bookedByMe").asBoolean()).isFalse();
        assertThat(theirs.get(1).get("available").asBoolean()).isFalse();
        assertThat(theirs.get(0).get("available").asBoolean()).isTrue();

        send("POST", "/api/v1/amenity-bookings", booking(hall, world.flat102(), at(tomorrow, 12), 180, 10),
                world.resident102Token())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AMENITY_SLOT_TAKEN"));
        send("GET", "/api/v1/amenity-bookings/" + bookingId, null, world.resident102Token())
                .andExpect(status().isForbidden());
        send("POST", "/api/v1/amenity-bookings/" + bookingId + "/approve", null, world.resident101Token())
                .andExpect(status().isForbidden());

        JsonNode confirmed = sendOk("POST", "/api/v1/amenity-bookings/" + bookingId + "/approve", null, world.adminToken());
        assertThat(confirmed.get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(notificationTypes(world.resident101Token())).contains("AMENITY_BOOKING");
        send("POST", "/api/v1/amenity-bookings/" + bookingId + "/approve", null, world.adminToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AMENITY_BOOKING_NOT_PENDING"));

        JsonNode upcoming = sendOk("GET", "/api/v1/amenity-bookings?scope=UPCOMING", null, world.resident101Token());
        assertThat(upcoming.get("content")).hasSize(1);
        assertThat(upcoming.get("totalElements").asLong()).isEqualTo(1);
        assertThat(sendOk("GET", "/api/v1/amenity-bookings?scope=UPCOMING", null, world.resident102Token()).get("content"))
                .isEmpty();
        assertThat(sendOk("GET", "/api/v1/amenity-bookings?scope=UPCOMING", null, world.adminToken()).get("content"))
                .hasSize(1);

        // Inside the 24-hour cutoff the booking can no longer be cancelled.
        Instant deadline = at(tomorrow, 12).minus(Duration.ofDays(1));
        clock.advance(Duration.between(clock.instant(), deadline).plusMinutes(1));
        send("POST", "/api/v1/amenity-bookings/" + bookingId + "/cancel", null, world.resident101Token())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AMENITY_BOOKING_NOT_CANCELLABLE"));

        // Once the slot is over it reads as COMPLETED, in PAST.
        clock.advance(Duration.ofDays(1).plusHours(4));
        assertThat(sendOk("GET", "/api/v1/amenity-bookings/" + bookingId, null, world.resident101Token())
                .get("status").asString()).isEqualTo("COMPLETED");
        JsonNode past = sendOk("GET", "/api/v1/amenity-bookings?scope=PAST", null, world.resident101Token());
        assertThat(past.get("content")).hasSize(1);
        assertThat(sendOk("GET", "/api/v1/amenity-bookings?scope=UPCOMING", null, world.resident101Token()).get("content"))
                .isEmpty();
    }

    @Test
    void bookingRulesMatchTheApp() throws Exception {
        String pool = create(pool());

        JsonNode free = sendOk("POST", "/api/v1/amenity-bookings", booking(pool, world.flat101(), at(tomorrow, 7), 60, 3),
                world.resident101Token());
        assertThat(free.get("status").asString()).as("no approval needed").isEqualTo("CONFIRMED");
        assertThat(free.get("fee").get("amount").asString()).isEqualTo("0.00");
        sendOk("POST", "/api/v1/amenity-bookings", booking(pool, world.flat101(), at(tomorrow, 8), 60, 1),
                world.resident101Token());
        send("POST", "/api/v1/amenity-bookings", booking(pool, world.flat101(), at(tomorrow, 9), 60, 1),
                world.resident101Token())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AMENITY_BOOKING_LIMIT"));

        send("POST", "/api/v1/amenity-bookings", booking(pool, world.flat102(), at(tomorrow, 10), 60, 5),
                world.resident102Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("guests"));
        send("POST", "/api/v1/amenity-bookings", booking(pool, world.flat102(), at(tomorrow, 10).plusSeconds(1800), 60, 1),
                world.resident102Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("startsAt"));
        send("POST", "/api/v1/amenity-bookings", booking(pool, world.flat102(), at(tomorrow.plusDays(2), 10), 60, 1),
                world.resident102Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("startsAt"));
        send("POST", "/api/v1/amenity-bookings", Map.of("amenityId", pool, "flatId", world.flat102(),
                        "startsAt", at(tomorrow, 10).toString(), "endsAt", at(tomorrow, 11).toString(), "guests", 1,
                        "note", "x".repeat(201)), world.resident102Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("note"));
        // Not the caller's flat.
        send("POST", "/api/v1/amenity-bookings", booking(pool, world.flat101(), at(tomorrow, 10), 60, 1),
                world.resident102Token())
                .andExpect(status().isForbidden());

        // Cancelled before the 1-hour cutoff: the slot is free again and the flat is under its limit.
        JsonNode cancelled = sendOk("POST", "/api/v1/amenity-bookings/" + free.get("id").asString() + "/cancel", null,
                world.resident101Token());
        assertThat(cancelled.get("status").asString()).isEqualTo("CANCELLED");
        sendOk("POST", "/api/v1/amenity-bookings", booking(pool, world.flat102(), at(tomorrow, 7), 60, 2),
                world.resident102Token());
        send("POST", "/api/v1/amenity-bookings/" + free.get("id").asString() + "/cancel", null, world.resident101Token())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AMENITY_BOOKING_NOT_CANCELLABLE"));

        // Closed for maintenance: listed, no slot available, booking refused.
        Map<String, Object> closed = pool();
        closed.put("active", false);
        sendOk("PUT", "/api/v1/amenities/" + pool, closed, world.adminToken());
        JsonNode slots = sendOk("GET", "/api/v1/amenities/" + pool + "/slots?date=" + tomorrow, null, world.resident102Token());
        assertThat(slots).hasSize(14);
        slots.forEach(s -> assertThat(s.get("available").asBoolean()).isFalse());
        send("POST", "/api/v1/amenity-bookings", booking(pool, world.flat102(), at(tomorrow, 12), 60, 1),
                world.resident102Token())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AMENITY_CLOSED"));
    }

    @Test
    void officeRejectsAPendingBooking() throws Exception {
        String hall = create(clubhouse());
        String id = sendOk("POST", "/api/v1/amenity-bookings", booking(hall, world.flat102(), at(tomorrow.plusDays(5), 18), 180, 40),
                world.resident102Token()).get("id").asString();
        send("POST", "/api/v1/amenity-bookings/" + id + "/reject", Map.of("reason", ""), world.adminToken())
                .andExpect(status().isBadRequest());
        JsonNode rejected = sendOk("POST", "/api/v1/amenity-bookings/" + id + "/reject",
                Map.of("reason", "Hall booked for the society AGM"), world.adminToken());
        assertThat(rejected.get("status").asString()).isEqualTo("REJECTED");
        assertThat(rejected.get("rejectionReason").asString()).isEqualTo("Hall booked for the society AGM");
        assertThat(notificationTypes(world.resident102Token())).contains("AMENITY_BOOKING");
        assertThat(sendOk("GET", "/api/v1/amenity-bookings?scope=PAST", null, world.resident102Token()).get("content"))
                .hasSize(1);
        send("POST", "/api/v1/amenity-bookings/" + id + "/cancel", null, world.resident102Token())
                .andExpect(status().isConflict());
        // The slot is free again.
        JsonNode slots = sendOk("GET", "/api/v1/amenities/" + hall + "/slots?date=" + tomorrow.plusDays(5), null,
                world.resident101Token());
        assertThat(slots.get(3).get("available").asBoolean()).isTrue();
    }

    @Test
    void amenityAdministration() throws Exception {
        create(clubhouse());
        send("POST", "/api/v1/amenities", clubhouse(), world.adminToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AMENITY_NAME_TAKEN"));
        Map<String, Object> badHours = pool();
        badHours.put("closesAt", "05:00");
        send("POST", "/api/v1/amenities", badHours, world.adminToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("closesAt"));
        send("POST", "/api/v1/amenities", pool(), world.resident101Token()).andExpect(status().isForbidden());
        send("GET", "/api/v1/amenities", null, world.guardToken()).andExpect(status().isForbidden());
        assertThat(sendOk("GET", "/api/v1/amenities", null, world.adminToken())).hasSize(1);

        // Another society cannot see the amenity.
        World other = worlds().build("Other Society");
        assertThat(sendOk("GET", "/api/v1/amenities", null, other.resident101Token())).isEmpty();
    }
}
