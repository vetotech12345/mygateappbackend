package com.mygateapp.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.mygateapp.society.entity.SocietyMembership;
import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.MutableClock;
import com.mygateapp.support.World;
import com.mygateapp.users.enums.UserStatus;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

/**
 * Security regression for configurable roles: each guarded dashboard operation needs exactly its own permission.
 * For every operation below, staff holding every other society permission are refused (403), and staff holding just
 * that permission, with its module's view permission as the role editor adds it, succeed. So a service that forgets a
 * check, checks the wrong code, or lets another permission or the residents' path in, fails here. The
 * Read-Only Admin sees every module and, like the Auditor, changes nothing. (Which predefined roles approve money is
 * checked in {@link RbacCatalogIT}.)
 *
 * <p>Each operation runs on fresh data: first the refused call, then the allowed one on the same data. The two staff
 * members keep their custom roles; only the roles' permissions change between operations (no new logins).
 */
class PermissionMatrixIT extends IntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final byte[] PDF = "%PDF-1.4\n% circular\n".getBytes(StandardCharsets.US_ASCII);
    private static final Map<String, Object> DRAFT = Map.of("title", "Water tank cleaning",
            "body", "No water supply on Sunday from 10 to 2.", "category", "MAINTENANCE", "audience", "ALL", "publish", false);
    private static final Target NONE = () -> null;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RolePermissionRegistry registry;

    @Autowired
    MutableClock clock;

    private final AtomicInteger sequence = new AtomicInteger();
    private final AtomicInteger bookingDays = new AtomicInteger();
    private World w;
    private LocalDate today;
    private String hall;
    private String vehicleClerkToken;

    @BeforeEach
    void world() throws Exception {
        w = worlds().build("Permission Matrix");
        today = clock.instant().atZone(IST).toLocalDate();
    }

    @TestFactory
    Stream<DynamicTest> everyOperationNeedsItsOwnPermission() throws Exception {
        List<String> society = jdbc.queryForList("SELECT code FROM permissions WHERE scope = 'SOCIETY' ORDER BY code",
                String.class);
        String without = customRole();
        String with = customRole();
        String withoutToken = staff(without, "Nina Without");
        String withToken = staff(with, "Vimal With");
        return operations().stream().map(op -> dynamicTest(op.toString(), () -> {
            assertThat(society).contains(op.permission());
            String target = op.target().create();
            grant(without, society.stream().filter(code -> !code.equals(op.permission())).toList());
            expectStatus(op, op.call().run(withoutToken, target), 403);
            grant(with, withModuleView(op.permission()));
            expectSuccess(op, op.call().run(withToken, target));
        }));
    }

    @Test
    void readOnlyTemplatesSeeButChangeNothing() throws Exception {
        String readOnly = staff("READ_ONLY_ADMIN", "Rohit Readonly");
        String auditor = staff("AUDITOR", "Anand Auditor");
        for (Operation op : operations()) {
            if (op.changesData()) {
                expectStatus(op, op.call().run(readOnly, op.target().create()), 403);
                expectStatus(op, op.call().run(auditor, op.target().create()), 403);
            } else if (op.permission().endsWith("_VIEW")) {
                // The Read-Only Admin sees every module of the society administration.
                expectSuccess(op, op.call().run(readOnly, op.target().create()));
            }
        }
    }

    // ------------------------------------------------------------------ operations

    private List<Operation> operations() {
        return List.of(
                read("RESIDENT_VIEW", "list residents", NONE, (t, id) -> send("GET", "/api/v1/residents", null, t)),
                read("RESIDENT_VIEW", "open a resident", this::resident,
                        (t, id) -> send("GET", "/api/v1/residents/" + id, null, t)),
                change("RESIDENT_CREATE", "add a resident", NONE, (t, id) -> send("POST", "/api/v1/residents",
                        Map.of("name", "Kiran Rao", "mobile", randomMobile(), "flatId", w.flat201(), "occupancy", "TENANT"), t)),
                change("RESIDENT_EDIT", "edit a resident", this::resident,
                        (t, id) -> send("PUT", "/api/v1/residents/" + id, Map.of("name", "Ravi Kumar Rao"), t)),
                change("RESIDENT_EDIT", "move a resident to another flat", this::resident,
                        (t, id) -> send("POST", "/api/v1/residents/" + id + "/transfer", Map.of("flatId", w.flat201()), t)),
                change("RESIDENT_DELETE", "end a residency", this::resident,
                        (t, id) -> send("POST", "/api/v1/residents/" + id + "/end", Map.of(), t)),
                change("RESIDENT_APPROVE", "approve a request to join a flat", this::joinRequest,
                        (t, id) -> send("POST", "/api/v1/residents/" + id + "/approve", null, t)),
                change("RESIDENT_APPROVE", "reject a request to join a flat", this::joinRequest,
                        (t, id) -> send("POST", "/api/v1/residents/" + id + "/reject", Map.of("reason", "Not known"), t)),

                read("STAFF_VIEW", "list domestic help", NONE, (t, id) -> send("GET", "/api/v1/domestic-staff", null, t)),
                change("STAFF_CREATE", "register domestic help", NONE,
                        (t, id) -> send("POST", "/api/v1/domestic-staff", helper(), t)),
                change("STAFF_EDIT", "edit domestic help", this::domesticHelp,
                        (t, id) -> send("PUT", "/api/v1/domestic-staff/" + id, helper(), t)),
                change("STAFF_EDIT", "switch domestic help off", this::domesticHelp, (t, id) -> send("PATCH",
                        "/api/v1/domestic-staff/" + id + "/status", Map.of("status", "INACTIVE"), t)),
                change("STAFF_APPROVE", "approve domestic help a resident registered", this::staffRegistration,
                        (t, id) -> send("POST", "/api/v1/domestic-staff/" + id + "/approve", null, t)),
                change("STAFF_APPROVE", "reject domestic help a resident registered", this::staffRegistration,
                        (t, id) -> send("POST", "/api/v1/domestic-staff/" + id + "/reject", Map.of("reason", "Not known"), t)),
                // The existing staff page approves by switching the registration on: STAFF_EDIT is not enough.
                change("STAFF_APPROVE", "switch on domestic help a resident registered", this::staffRegistration,
                        (t, id) -> send("PATCH", "/api/v1/domestic-staff/" + id + "/status", Map.of("status", "ACTIVE"), t)),

                read("VEHICLE_VIEW", "list vehicles", NONE, (t, id) -> send("GET", "/api/v1/vehicles", null, t)),
                change("VEHICLE_CREATE", "register a society vehicle", NONE,
                        (t, id) -> send("POST", "/api/v1/vehicles", societyVehicle(), t)),
                change("VEHICLE_EDIT", "edit a vehicle", this::approvedVehicle,
                        (t, id) -> send("PATCH", "/api/v1/vehicles/" + id, Map.of("color", "Blue"), t)),
                change("VEHICLE_APPROVE", "approve a vehicle", this::pendingVehicle,
                        (t, id) -> send("POST", "/api/v1/vehicles/" + id + "/approve", Map.of(), t)),
                change("VEHICLE_APPROVE", "reject a vehicle", this::pendingVehicle, (t, id) -> send("POST",
                        "/api/v1/vehicles/" + id + "/reject", Map.of("remarks", "Unknown vehicle"), t)),
                change("VEHICLE_APPROVE", "suspend a vehicle", this::approvedVehicle, (t, id) -> send("POST",
                        "/api/v1/vehicles/" + id + "/suspend", Map.of("remarks", "Pass misused"), t)),

                read("GUARD_VIEW", "list guards", NONE, (t, id) -> send("GET", "/api/v1/guards", null, t)),
                read("GUARD_VIEW", "open a guard", this::guard, (t, id) -> send("GET", "/api/v1/guards/" + id, null, t)),
                change("GUARD_CREATE", "register a guard", NONE, (t, id) -> send("POST", "/api/v1/guards",
                        Map.of("name", "Mohan Singh", "mobile", randomMobile()), t)),
                change("GUARD_EDIT", "edit a guard", this::guard,
                        (t, id) -> send("PUT", "/api/v1/guards/" + id, Map.of("name", "Mohan Lal Singh"), t)),
                change("GUARD_EDIT", "switch a guard off", this::guard, (t, id) -> send("PATCH",
                        "/api/v1/guards/" + id + "/status", Map.of("status", "INACTIVE"), t)),
                change("GUARD_ASSIGN", "post a guard to a gate", this::guard, (t, id) -> send("POST",
                        "/api/v1/guards/" + id + "/assignments", Map.of("gateId", w.gateId(), "shiftName", "Night shift",
                                "shiftStart", "20:00", "shiftEnd", "08:00"), t)),

                read("BILL_VIEW", "list every flat's bills", NONE,
                        (t, id) -> send("GET", "/api/v1/maintenance-bills", null, t)),
                change("BILL_CREATE", "issue a bill", NONE,
                        (t, id) -> send("POST", "/api/v1/maintenance-bills", billRequest(), t)),
                change("BILL_PAYMENT_RECORD", "record a bill payment", this::bill, (t, id) -> send("POST",
                        "/api/v1/maintenance-bills/" + id + "/payments", Map.of("amount", "1000", "method", "UPI"), t)),
                change("BILL_WAIVE", "waive a bill", this::bill, (t, id) -> send("POST",
                        "/api/v1/maintenance-bills/" + id + "/waive", Map.of("note", "Hardship"), t)),
                change("BILL_WAIVE", "waive a late fee", this::lateFee, (t, id) -> send("POST",
                        "/api/v1/maintenance-bills/late-fees/" + id + "/waive", Map.of("note", "First delay"), t)),
                read("BILL_VIEW", "see the billing settings", NONE,
                        (t, id) -> send("GET", "/api/v1/maintenance-bills/settings", null, t)),
                change("BILL_SETTINGS_MANAGE", "set the late fee policy", NONE, (t, id) -> send("PUT",
                        "/api/v1/maintenance-bills/settings", Map.of("lateFeeType", "FLAT", "lateFeeAmount", "100",
                                "remindersEnabled", true), t)),
                read("BILL_VIEW", "list every flat's payments", NONE,
                        (t, id) -> send("GET", "/api/v1/maintenance-bills/payments", null, t)),
                read("BILL_VIEW", "open a payment receipt", this::receipt,
                        (t, id) -> send("GET", "/api/v1/maintenance-bills/receipts/" + id, null, t)),
                read("BILL_VIEW", "download a receipt PDF", this::receipt,
                        (t, id) -> send("GET", "/api/v1/maintenance-bills/receipts/" + id + "/pdf", null, t)),
                read("BILL_VIEW", "see the outstanding dues", NONE,
                        (t, id) -> send("GET", "/api/v1/maintenance-bills/dues", null, t)),
                read("BILL_VIEW", "reconcile the collections", NONE,
                        (t, id) -> send("GET", "/api/v1/maintenance-bills/reconciliation", null, t)),

                read("COMPLAINT_VIEW", "list every flat's complaints", NONE,
                        (t, id) -> send("GET", "/api/v1/complaints", null, t)),
                read("COMPLAINT_VIEW", "open a complaint", this::complaint,
                        (t, id) -> send("GET", "/api/v1/complaints/" + id, null, t)),
                change("COMPLAINT_EDIT", "change a complaint's status", this::complaint, (t, id) -> send("PATCH",
                        "/api/v1/complaints/" + id + "/status", Map.of("status", "IN_PROGRESS"), t)),
                change("COMPLAINT_EDIT", "reply to a complaint", this::complaint, (t, id) -> send("POST",
                        "/api/v1/complaints/" + id + "/comments", Map.of("body", "Looking into it", "internal", true), t)),
                change("COMPLAINT_EDIT", "add admin remarks", this::complaint, (t, id) -> send("PUT",
                        "/api/v1/complaints/" + id, Map.of("adminRemarks", "Lift company called"), t)),
                change("COMPLAINT_ASSIGN", "assign a complaint", this::complaint, (t, id) -> send("PUT",
                        "/api/v1/complaints/" + id, Map.of("assignedToUserId", adminUserId()), t)),
                read("COMPLAINT_ASSIGN", "list who complaints can be assigned to", NONE,
                        (t, id) -> send("GET", "/api/v1/complaints/assignees", null, t)),
                read("COMPLAINT_VIEW", "read a complaint's chat", this::complaint,
                        (t, id) -> send("GET", "/api/v1/complaints/" + id + "/messages", null, t)),
                read("COMPLAINT_VIEW", "mark a complaint's chat read", this::complaint, (t, id) -> send("POST",
                        "/api/v1/complaints/" + id + "/messages/read", Map.of("upTo", 0), t)),
                change("COMPLAINT_EDIT", "answer in a complaint's chat", this::complaint, (t, id) -> send("POST",
                        "/api/v1/complaints/" + id + "/messages", Map.of("body", "We are on it"), t)),
                change("COMPLAINT_EDIT", "write an internal note in a complaint's chat", this::complaint,
                        (t, id) -> send("POST", "/api/v1/complaints/" + id + "/messages",
                                Map.of("body", "Vendor called", "internal", true), t)),

                read("AMENITY_VIEW", "list every flat's bookings", NONE,
                        (t, id) -> send("GET", "/api/v1/amenity-bookings", null, t)),
                change("AMENITY_APPROVE", "confirm a booking", () -> booking(w.flat101(), w.resident101Token()),
                        (t, id) -> send("POST", "/api/v1/amenity-bookings/" + id + "/approve", null, t)),
                change("AMENITY_APPROVE", "reject a booking", () -> booking(w.flat102(), w.resident102Token()),
                        (t, id) -> send("POST", "/api/v1/amenity-bookings/" + id + "/reject",
                                Map.of("reason", "Hall closed for repairs"), t)),
                change("AMENITY_MANAGE", "add an amenity", NONE, (t, id) -> send("POST", "/api/v1/amenities", amenity(), t)),
                change("AMENITY_MANAGE", "change an amenity", this::amenityId,
                        (t, id) -> send("PUT", "/api/v1/amenities/" + id, amenity(), t)),

                change("NOTICE_CREATE", "draft a notice", NONE, (t, id) -> send("POST", "/api/v1/notices", DRAFT, t)),
                change("NOTICE_EDIT", "edit a notice", this::notice,
                        (t, id) -> send("PUT", "/api/v1/notices/" + id, DRAFT, t)),
                change("NOTICE_EDIT", "attach a file to someone else's notice", this::notice, this::attach),
                change("NOTICE_PUBLISH", "publish a notice", this::notice,
                        (t, id) -> send("POST", "/api/v1/notices/" + id + "/publish", null, t)),
                change("NOTICE_DELETE", "delete a notice", this::notice,
                        (t, id) -> send("DELETE", "/api/v1/notices/" + id, null, t)),

                read("REPORT_VIEW", "open the society dashboard", NONE,
                        (t, id) -> send("GET", "/api/v1/admin/dashboard", null, t)),
                read("AUDIT_VIEW", "read the audit log", NONE, (t, id) -> send("GET", "/api/v1/audit-logs", null, t)),
                change("GATE_MANAGE", "add a gate", NONE, (t, id) -> send("POST", "/api/v1/gates",
                        Map.of("name", "Service gate " + sequence.incrementAndGet()), t)),

                read("EMERGENCY_ALERT_VIEW", "list every SOS", NONE,
                        (t, id) -> send("GET", "/api/v1/emergency-alerts", null, t)),
                read("EMERGENCY_ALERT_VIEW", "open an SOS", this::sos,
                        (t, id) -> send("GET", "/api/v1/emergency-alerts/" + id, null, t)),
                change("EMERGENCY_ALERT_MANAGE", "acknowledge an SOS", this::sos,
                        (t, id) -> send("POST", "/api/v1/emergency-alerts/" + id + "/acknowledge", null, t)),
                change("EMERGENCY_ALERT_MANAGE", "resolve an SOS", this::sos, (t, id) -> send("POST",
                        "/api/v1/emergency-alerts/" + id + "/resolve", Map.of("note", "Ambulance called"), t)),

                read("GATE_PASS_LOG_VIEW", "list gate passes", NONE,
                        (t, id) -> send("GET", "/api/v1/gate-passes", null, t)),
                read("GATE_PASS_LOG_VIEW", "open a gate pass", this::gatePass,
                        (t, id) -> send("GET", "/api/v1/gate-passes/" + id, null, t)),
                read("GATE_PASS_LOG_VIEW", "list kid exit passes", NONE,
                        (t, id) -> send("GET", "/api/v1/kid-exit-passes?scope=PAST", null, t)),

                read("DELIVERY_LOG_VIEW", "list parcels at the desk", NONE,
                        (t, id) -> send("GET", "/api/v1/parcels", null, t)),
                read("DELIVERY_LOG_VIEW", "open a parcel", this::parcel,
                        (t, id) -> send("GET", "/api/v1/parcels/" + id, null, t)),

                read("COMMUNITY_VIEW", "list polls", NONE, (t, id) -> send("GET", "/api/v1/polls", null, t)),
                read("COMMUNITY_VIEW", "open a poll", this::poll, (t, id) -> send("GET", "/api/v1/polls/" + id, null, t)),
                read("COMMUNITY_VIEW", "list events", NONE, (t, id) -> send("GET", "/api/v1/events", null, t)),
                change("COMMUNITY_MODERATE", "close someone's poll early", this::poll,
                        (t, id) -> send("POST", "/api/v1/polls/" + id + "/close", null, t)),
                change("COMMUNITY_MODERATE", "cancel someone's event", this::event, (t, id) -> send("POST",
                        "/api/v1/events/" + id + "/cancel", Map.of("reason", "Clubhouse under repair"), t)));
    }

    /** A guarded operation: the permission it needs, fresh data to run it on, and the call. */
    private record Operation(String permission, String description, boolean changesData, Target target, Call call) {
        @Override
        public String toString() {
            return permission + ": " + description;
        }
    }

    @FunctionalInterface
    private interface Target {
        /** Creates the data the operation works on (as the Society Admin or a resident) and returns its id. */
        String create() throws Exception;
    }

    @FunctionalInterface
    private interface Call {
        ResultActions run(String token, String targetId) throws Exception;
    }

    private static Operation read(String permission, String description, Target target, Call call) {
        return new Operation(permission, description, false, target, call);
    }

    private static Operation change(String permission, String description, Target target, Call call) {
        return new Operation(permission, description, true, target, call);
    }

    // ------------------------------------------------------------------ data

    private String resident() throws Exception {
        return id(sendOk("POST", "/api/v1/residents", Map.of("name", "Ravi Kumar", "mobile", randomMobile(),
                "flatId", w.flat102(), "occupancy", "TENANT"), w.adminToken()));
    }

    /** The owner of A-101 adds a tenant: a request that waits for approval. */
    private String joinRequest() throws Exception {
        JsonNode request = sendOk("POST", "/api/v1/residents", Map.of("name", "Tina Tenant", "mobile", randomMobile(),
                "flatId", w.flat101(), "occupancy", "TENANT"), w.resident101Token());
        assertThat(request.get("status").asString()).isEqualTo("PENDING");
        return id(request);
    }

    private static Map<String, Object> helper() {
        return Map.of("name", "Sunita Devi", "mobile", randomMobile(), "category", "MAID");
    }

    private String domesticHelp() throws Exception {
        return id(sendOk("POST", "/api/v1/domestic-staff", helper(), w.adminToken()));
    }

    /** Someone new to the society a resident registered: waits for the office (alternating flats, each has a limit). */
    private String staffRegistration() throws Exception {
        boolean first = sequence.incrementAndGet() % 2 == 0;
        JsonNode result = sendOk("POST", "/api/v1/domestic-staff/registrations", Map.of(
                "flatId", first ? w.flat101() : w.flat102(), "name", "Meena Kumari", "mobile", randomMobile(),
                "category", "BABYSITTER"), first ? w.resident101Token() : w.resident102Token());
        assertThat(result.get("outcome").asString()).isEqualTo("SUBMITTED");
        return id(result.get("staff"));
    }

    private static Map<String, Object> societyVehicle() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        String number = String.format("MH%02d%c%c%04d", random.nextInt(1, 100), (char) ('A' + random.nextInt(26)),
                (char) ('A' + random.nextInt(26)), random.nextInt(1000, 10000));
        return Map.of("registrationNumber", number, "vehicleType", "CAR", "category", "SERVICE",
                "ownerName", "Lift maintenance");
    }

    private String approvedVehicle() throws Exception {
        JsonNode vehicle = sendOk("POST", "/api/v1/vehicles", societyVehicle(), w.adminToken());
        assertThat(vehicle.get("registration").get("status").asString()).isEqualTo("APPROVED");
        return id(vehicle);
    }

    /** Registered by office staff who may not approve vehicles, so it waits for an approver. */
    private String pendingVehicle() throws Exception {
        if (vehicleClerkToken == null) {
            String clerk = customRole();
            grant(clerk, List.of("VEHICLE_VIEW", "VEHICLE_CREATE"));
            vehicleClerkToken = staff(clerk, "Vijay Vehicles");
        }
        JsonNode vehicle = sendOk("POST", "/api/v1/vehicles", societyVehicle(), vehicleClerkToken);
        assertThat(vehicle.get("registration").get("status").asString()).isEqualTo("PENDING");
        return id(vehicle);
    }

    private String guard() throws Exception {
        return id(sendOk("POST", "/api/v1/guards", Map.of("name", "Mohan Singh", "mobile", randomMobile()),
                w.adminToken()));
    }

    /** A bill for A-101 for a month nobody billed yet. */
    private Map<String, Object> billRequest() {
        LocalDate period = today.withDayOfMonth(1).minusMonths(sequence.incrementAndGet());
        return Map.of("flatId", w.flat101(), "period", period.toString(), "dueDate", period.plusDays(10).toString(),
                "lines", List.of(Map.of("label", "Maintenance", "amount", "4500")));
    }

    private String bill() throws Exception {
        return id(sendOk("POST", "/api/v1/maintenance-bills", billRequest(), w.adminToken()));
    }

    /** A ₹100 late fee on a fresh bill, as the billing job would have charged it (V23). */
    private String lateFee() throws Exception {
        UUID billId = UUID.fromString(bill());
        UUID feeId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO maintenance_bill_late_fees (id, society_id, bill_id, charge_no, charged_on, amount, status,
                                                        created_at, updated_at, version)
                VALUES (?, ?, ?, 1, ?, 100, 'ACTIVE', now(), now(), 0)""", feeId, w.societyId(), billId, today);
        jdbc.update("INSERT INTO maintenance_bill_lines (bill_id, position, label, amount, kind, late_fee_id) "
                + "VALUES (?, 1, 'Late fee', 100, 'LATE_FEE', ?)", billId, feeId);
        jdbc.update("UPDATE maintenance_bills SET total = total + 100 WHERE id = ?", billId);
        return feeId.toString();
    }

    /** The receipt of a payment the office recorded. */
    private String receipt() throws Exception {
        JsonNode paid = sendOk("POST", "/api/v1/maintenance-bills/" + bill() + "/payments",
                Map.of("amount", "1000", "method", "UPI"), w.adminToken());
        return paid.get("payments").get(0).get("receiptId").asString();
    }

    private String complaint() throws Exception {
        return id(sendOk("POST", "/api/v1/complaints", Map.of("category", "LIFT", "title", "Lift stuck",
                "description", "The lift has been stuck since morning.", "flatId", w.flat101()), w.resident101Token()));
    }

    private UUID adminUserId() {
        return jdbc.queryForObject("""
                SELECT user_id FROM society_memberships
                WHERE society_id = ? AND role_code = 'SOCIETY_ADMIN' AND status = 'ACTIVE' LIMIT 1""",
                UUID.class, w.societyId());
    }

    private Map<String, Object> amenity() {
        Map<String, Object> request = new HashMap<>();
        request.put("name", "Party hall " + sequence.incrementAndGet());
        request.put("opensAt", "09:00");
        request.put("closesAt", "21:00");
        request.put("slotMinutes", 180);
        request.put("maxGuests", 60);
        request.put("maxAdvanceDays", 30);
        request.put("requiresApproval", true);
        request.put("cancelCutoffMinutes", 1440);
        return request;
    }

    private String amenityId() throws Exception {
        return id(sendOk("POST", "/api/v1/amenities", amenity(), w.adminToken()));
    }

    /** A booking that needs the office's approval, on a day of its own (at most two upcoming per flat). */
    private String booking(UUID flatId, String residentToken) throws Exception {
        if (hall == null) {
            hall = amenityId();
        }
        LocalDate day = today.plusDays(bookingDays.incrementAndGet());
        JsonNode booking = sendOk("POST", "/api/v1/amenity-bookings", Map.of("amenityId", hall, "flatId", flatId,
                "startsAt", day.atTime(12, 0).atZone(IST).toInstant().toString(),
                "endsAt", day.atTime(15, 0).atZone(IST).toInstant().toString(), "guests", 20), residentToken);
        assertThat(booking.get("status").asString()).isEqualTo("PENDING");
        return id(booking);
    }

    /** An SOS from A-101; an earlier one still open is cancelled first (one open alert per flat). */
    private String sos() throws Exception {
        for (JsonNode open : sendOk("GET", "/api/v1/emergency-alerts?active=true", null, w.resident101Token()).get("content")) {
            sendOk("POST", "/api/v1/emergency-alerts/" + id(open) + "/cancel", Map.of(), w.resident101Token());
        }
        return id(sendOk("POST", "/api/v1/emergency-alerts", Map.of("category", "MEDICAL", "flatId", w.flat101()),
                w.resident101Token()));
    }

    private String gatePass() throws Exception {
        java.time.Instant now = clock.instant();
        return id(sendOk("POST", "/api/v1/gate-passes", Map.of("flatId", w.flat101(), "purpose", "REPAIR",
                "items", List.of(Map.of("name", "Microwave", "quantity", 1)), "carrier", Map.of("name", "Raju Movers"),
                "validFrom", now.toString(), "validUntil", now.plusSeconds(3600).toString()), w.resident101Token()));
    }

    private String parcel() throws Exception {
        return id(sendOk("POST", "/api/v1/parcels", Map.of("flatId", w.flat101(), "courier", "Amazon"), w.guardToken()));
    }

    private String poll() throws Exception {
        return id(sendOk("POST", "/api/v1/polls", Map.of("question", "Should we repaint the lobby this year?",
                "options", List.of("Yes", "No"), "closesAt", clock.instant().plusSeconds(86_400).toString()),
                w.resident101Token()));
    }

    private String event() throws Exception {
        java.time.Instant starts = clock.instant().plusSeconds(86_400);
        return id(sendOk("POST", "/api/v1/events", Map.of("title", "Diwali get-together", "description", "Snacks and music",
                "category", "FESTIVAL", "venue", "Clubhouse", "startsAt", starts.toString(),
                "endsAt", starts.plusSeconds(10_800).toString()), w.resident101Token()));
    }

    private String notice() throws Exception {
        return id(sendOk("POST", "/api/v1/notices", DRAFT, w.adminToken()));
    }

    private ResultActions attach(String token, String noticeId) throws Exception {
        return mvc.perform(multipart("/api/v1/notices/" + noticeId + "/attachments")
                .file(new MockMultipartFile("file", "circular.pdf", "application/pdf", PDF))
                .header("Authorization", "Bearer " + token));
    }

    // ------------------------------------------------------------------ roles and staff

    /** A custom staff role of the world's society, without permissions yet. */
    private String customRole() {
        String code = "M_" + Integer.toString(ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE), 36).toUpperCase();
        jdbc.update("""
                INSERT INTO roles (code, description, scope, name, category, base_type, society_id)
                VALUES (?, 'Permission matrix', 'SOCIETY', ?, 'CUSTOM', 'ADMIN', ?)""", code, "Matrix " + code, w.societyId());
        return code;
    }

    /** Replaces the role's permissions; holders get them with their next request. */
    private void grant(String role, Collection<String> permissions) {
        jdbc.update("DELETE FROM role_permissions WHERE role_code = ?", role);
        jdbc.batchUpdate("INSERT INTO role_permissions (role_code, permission_code) VALUES (?, ?)",
                permissions.stream().map(code -> new Object[] {role, code}).toList());
        registry.reload();
    }

    /** The permission and the view permission of its module, as the role editor ticks them together. */
    private List<String> withModuleView(String permission) {
        return jdbc.queryForList("""
                SELECT v.code FROM permissions p
                JOIN permissions v ON v.module_code = p.module_code AND v.action = 'VIEW' AND v.scope = 'SOCIETY'
                WHERE p.code = ?
                UNION SELECT ?""", String.class, permission, permission);
    }

    /** A new person holding {@code role} in the world's society; returns their access token. */
    private String staff(String role, String name) throws Exception {
        String mobile = randomMobile();
        UUID userId = data.user(mobile, name, UserStatus.ACTIVE).getId();
        data.membership(userId, w.societyId(), role, SocietyMembership.Status.ACTIVE);
        return accessToken(mobile);
    }

    // ------------------------------------------------------------------ assertions

    private static void expectStatus(Operation op, ResultActions result, int expected) throws Exception {
        MvcResult response = result.andReturn();
        assertThat(response.getResponse().getStatus())
                .as("%s → %s", op, response.getResponse().getContentAsString())
                .isEqualTo(expected);
    }

    private static void expectSuccess(Operation op, ResultActions result) throws Exception {
        MvcResult response = result.andReturn();
        assertThat(response.getResponse().getStatus())
                .as("%s → %s", op, response.getResponse().getContentAsString())
                .isBetween(200, 299);
    }

    private static String id(JsonNode node) {
        return node.get("id").asString();
    }
}
