package com.mygateapp.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.billing.service.MaintenanceBillJobs;
import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.MutableClock;
import com.mygateapp.support.World;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Advanced maintenance billing (V23): late fees and their waiver, reminders, receipts (JSON and PDF), payment history,
 * dues and reconciliation. The billing job is switched off in tests and run here directly, with the clock moved to
 * fixed times of the society's day (always forward, so the tokens stay valid).
 */
class AdvancedBillingIT extends IntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final String SETTINGS = "/api/v1/maintenance-bills/settings";

    @Autowired
    MutableClock clock;

    @Autowired
    MaintenanceBillJobs jobs;

    @Autowired
    JdbcTemplate jdbc;

    World world;
    /** Tomorrow in the society, the day each test starts on (at 10:30). */
    LocalDate today;

    @BeforeEach
    void setUp() throws Exception {
        world = worlds().build("Advanced Billing Society");
        today = LocalDate.now(IST).plusDays(1);
        moveTo(today, LocalTime.of(10, 30));
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    private void moveTo(LocalDate day, LocalTime time) {
        clock.advance(Duration.between(clock.instant(), LocalDateTime.of(day, time).atZone(IST).toInstant()));
    }

    private JsonNode settings(Map<String, Object> body) throws Exception {
        return sendOk("PUT", SETTINGS, body, world.adminToken());
    }

    private JsonNode issue(UUID flatId, LocalDate due, String amount) throws Exception {
        return sendOk("POST", "/api/v1/maintenance-bills", Map.of("flatId", flatId, "period",
                due.withDayOfMonth(1).toString(), "dueDate", due.toString(), "lines",
                List.of(Map.of("label", "Maintenance", "amount", amount))), world.adminToken());
    }

    private JsonNode bill(JsonNode bill, String token) throws Exception {
        return sendOk("GET", "/api/v1/maintenance-bills/" + bill.get("id").asString(), null, token);
    }

    private JsonNode pay(JsonNode bill, String amount, String method) throws Exception {
        return sendOk("POST", "/api/v1/maintenance-bills/" + bill.get("id").asString() + "/payments",
                Map.of("amount", amount, "method", method, "reference", method + "-REF"), world.adminToken());
    }

    private List<JsonNode> notifications(String token) throws Exception {
        JsonNode page = sendOk("GET", "/api/v1/notifications?size=50", null, token);
        return StreamSupport.stream(page.get("content").spliterator(), false).toList();
    }

    private List<String> titles(String token) throws Exception {
        return notifications(token).stream().map(n -> n.get("title").asString()).toList();
    }

    private static JsonNode withoutUpdatedAt(JsonNode settings) {
        tools.jackson.databind.node.ObjectNode copy = (tools.jackson.databind.node.ObjectNode) settings.deepCopy();
        copy.remove("updatedAt");
        return copy;
    }

    private static String amount(JsonNode node, String field) {
        return node.get(field).get("amount").asString();
    }

    private static UUID id(JsonNode node) {
        return UUID.fromString(node.get("id").asString());
    }

    /*
     * The job handles every society in the test database, including bills other tests left behind, so the tests look
     * at what it did to their own bills rather than at its total.
     */

    private int lateFees(JsonNode bill) {
        return jdbc.queryForObject("SELECT count(*) FROM maintenance_bill_late_fees WHERE bill_id = ?", Integer.class,
                id(bill));
    }

    private List<Integer> reminders(JsonNode bill) {
        return jdbc.queryForList("SELECT offset_days FROM maintenance_bill_reminders WHERE bill_id = ? ORDER BY 1",
                Integer.class, id(bill));
    }

    private long count(List<String> titles, String title) {
        return titles.stream().filter(title::equals).count();
    }

    // ------------------------------------------------------------------ late fees

    @Test
    void aLateFeeIsChargedOnceAfterTheGracePeriodAndTheOfficeCanWaiveIt() throws Exception {
        JsonNode policy = settings(Map.of("lateFeeType", "FLAT", "lateFeeAmount", "150", "lateFeeGraceDays", 3,
                "remindersEnabled", false));
        assertThat(policy.get("lateFeeType").asString()).isEqualTo("FLAT");
        assertThat(amount(policy, "lateFeeAmount")).isEqualTo("150.00");
        assertThat(policy.get("lateFeePercent").isNull()).isTrue();
        assertThat(policy.get("lateFeeRepeat").asString()).isEqualTo("ONCE");
        assertThat(policy.get("lateFeeEffectiveFrom").asString()).isEqualTo(today.toString());
        assertThat(policy.get("remindersEnabled").asBoolean()).isFalse();
        assertThat(policy.get("reminderDays").toString()).isEqualTo("[-3,0,7]");
        assertThat(withoutUpdatedAt(sendOk("GET", SETTINGS, null, world.adminToken()))).isEqualTo(withoutUpdatedAt(policy));

        LocalDate due = today.plusDays(2);
        JsonNode issued = issue(world.flat101(), due, "4500");
        JsonNode coming = issued.get("upcomingLateFee");
        assertThat(coming.get("chargeOn").asString()).isEqualTo(due.plusDays(4).toString());
        assertThat(amount(coming, "amount")).isEqualTo("150.00");
        assertThat(coming.get("monthly").asBoolean()).isFalse();
        assertThat(issued.get("lateFees")).isEmpty();
        assertThat(issued.get("lines").get(0).get("kind").asString()).isEqualTo("CHARGE");

        jobs.run();
        assertThat(lateFees(issued)).isZero();
        moveTo(due.plusDays(3), LocalTime.of(10, 30)); // last day of grace
        jobs.run();
        assertThat(lateFees(issued)).isZero();
        moveTo(due.plusDays(4), LocalTime.of(6, 0));
        assertThat(jobs.run()).isPositive();
        jobs.run();
        assertThat(lateFees(issued)).as("charged once").isOne();

        JsonNode late = bill(issued, world.resident101Token());
        assertThat(late.get("lines")).hasSize(2);
        assertThat(late.get("lines").get(1).get("kind").asString()).isEqualTo("LATE_FEE");
        assertThat(late.get("lines").get(1).get("label").asString()).isEqualTo("Late fee");
        assertThat(amount(late, "total")).isEqualTo("4650.00");
        assertThat(late.get("status").asString()).isEqualTo("UNPAID");
        JsonNode fee = late.get("lateFees").get(0);
        assertThat(fee.get("chargeNo").asInt()).isEqualTo(1);
        assertThat(fee.get("chargedOn").asString()).isEqualTo(due.plusDays(4).toString());
        assertThat(amount(fee, "amount")).isEqualTo("150.00");
        assertThat(fee.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(fee.get("percent").isNull()).isTrue();
        assertThat(late.get("upcomingLateFee").isNull()).isTrue();
        assertThat(count(titles(world.resident101Token()), "Late fee added")).isOne();
        assertThat(titles(world.resident102Token())).doesNotContain("Late fee added");

        JsonNode summary = sendOk("GET", "/api/v1/maintenance-bills/summary", null, world.resident101Token());
        assertThat(amount(summary, "outstanding")).isEqualTo("4650.00");
        assertThat(amount(summary, "overdueAmount")).isEqualTo("4650.00");
        assertThat(amount(summary, "lateFees")).isEqualTo("150.00");
        assertThat(summary.get("overdueCount").asLong()).isEqualTo(1);

        String waive = "/api/v1/maintenance-bills/late-fees/" + fee.get("id").asString() + "/waive";
        send("POST", waive, Map.of("note", "Please"), world.resident101Token()).andExpect(status().isForbidden());

        // Paying the charges leaves the late fee; waiving it settles the bill.
        assertThat(pay(late, "4500", "UPI").get("status").asString()).isEqualTo("PARTIALLY_PAID");
        JsonNode waived = sendOk("POST", waive, Map.of("note", "First delay, waived by the committee"), world.adminToken());
        assertThat(waived.get("status").asString()).isEqualTo("PAID");
        assertThat(amount(waived, "total")).isEqualTo("4500.00");
        assertThat(waived.get("lines")).hasSize(1);
        assertThat(waived.get("lateFees").get(0).get("status").asString()).isEqualTo("WAIVED");
        assertThat(waived.get("lateFees").get(0).get("waiveNote").asString()).isEqualTo("First delay, waived by the committee");
        assertThat(waived.get("lateFees").get(0).get("waivedAt").isNull()).isFalse();
        assertThat(titles(world.resident101Token())).contains("Late fee waived");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE society_id = ? AND action = ?",
                Long.class, world.societyId(), "BILL_LATE_FEE_WAIVED")).isOne();
        send("POST", waive, null, world.adminToken()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BILL_LATE_FEE_NOT_WAIVABLE"));
    }

    @Test
    void aLateFeeAlreadyPaidCannotBeWaived() throws Exception {
        settings(Map.of("lateFeeType", "FLAT", "lateFeeAmount", "100", "remindersEnabled", false));
        JsonNode issued = issue(world.flat101(), today, "1000");
        moveTo(today.plusDays(1), LocalTime.of(10, 0));
        jobs.run();
        assertThat(lateFees(issued)).isOne();
        JsonNode late = bill(issued, world.adminToken());
        assertThat(pay(late, "1100", "CASH").get("status").asString()).isEqualTo("PAID");
        send("POST", "/api/v1/maintenance-bills/late-fees/" + late.get("lateFees").get(0).get("id").asString() + "/waive",
                null, world.adminToken())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("BILL_LATE_FEE_NOT_WAIVABLE"));
        send("POST", "/api/v1/maintenance-bills/late-fees/" + UUID.randomUUID() + "/waive", null, world.adminToken())
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("BILL_LATE_FEE_NOT_FOUND"));
    }

    @Test
    void monthlyPercentageLateFeesStopAtTheCap() throws Exception {
        settings(Map.of("lateFeeType", "PERCENT", "lateFeePercent", "2", "lateFeeRepeat", "MONTHLY", "lateFeeCap", "200",
                "remindersEnabled", false));
        JsonNode issued = issue(world.flat101(), today, "4500");
        assertThat(issued.get("upcomingLateFee").get("percent").asString()).isEqualTo("2.00");
        assertThat(amount(issued.get("upcomingLateFee"), "amount")).isEqualTo("90.00");
        assertThat(issued.get("upcomingLateFee").get("monthly").asBoolean()).isTrue();

        LocalDate first = today.plusDays(1);
        moveTo(first, LocalTime.of(10, 0));
        jobs.run();
        assertThat(lateFees(issued)).isOne();
        moveTo(first.plusMonths(1).minusDays(1), LocalTime.of(10, 0));
        jobs.run();
        assertThat(lateFees(issued)).as("not a month yet").isOne();
        moveTo(first.plusMonths(1), LocalTime.of(10, 0));
        jobs.run();
        assertThat(lateFees(issued)).isEqualTo(2);
        moveTo(first.plusMonths(2), LocalTime.of(10, 0));
        jobs.run();
        assertThat(lateFees(issued)).isEqualTo(3);
        moveTo(first.plusMonths(3), LocalTime.of(10, 0));
        jobs.run();
        assertThat(lateFees(issued)).as("cap reached").isEqualTo(3);
        // Sessions end after 30 days of the (moved) clock: back to the first day to read the bill.
        clock.reset();
        moveTo(today, LocalTime.of(10, 30));

        JsonNode late = bill(issued, world.resident101Token());
        List<String> amounts = new ArrayList<>();
        late.get("lateFees").forEach(f -> amounts.add(f.get("amount").get("amount").asString()));
        assertThat(amounts).containsExactly("90.00", "90.00", "20.00");
        assertThat(late.get("lateFees").get(0).get("percent").asString()).isEqualTo("2.00");
        assertThat(late.get("lateFees").get(0).get("base").get("amount").asString()).isEqualTo("4500.00");
        assertThat(late.get("lines").get(1).get("label").asString())
                .isEqualTo("Late fee (" + DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH).format(first) + ")");
        assertThat(amount(late, "total")).isEqualTo("4700.00");
        assertThat(late.get("upcomingLateFee").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT late_fee_next_on FROM maintenance_bills WHERE id = ?", LocalDate.class,
                UUID.fromString(issued.get("id").asString()))).isEqualTo(LocalDate.of(9999, 12, 31));
    }

    @Test
    void aPolicyNeverReachesBackAndIsValidated() throws Exception {
        LocalDate yesterday = today.minusDays(1);
        JsonNode overdue = issue(world.flat101(), yesterday, "2000");
        JsonNode policy = settings(Map.of("lateFeeType", "FLAT", "lateFeeAmount", "100", "remindersEnabled", true,
                "reminderDays", List.of(5, -2, 0, 5)));
        assertThat(policy.get("reminderDays").toString()).isEqualTo("[-2,0,5]");
        moveTo(today.plusDays(3), LocalTime.of(8, 0));
        jobs.run();
        assertThat(lateFees(overdue)).as("the bill was due before the policy started").isZero();
        assertThat(bill(overdue, world.resident101Token()).get("lateFees")).isEmpty();
        assertThat(bill(overdue, world.resident101Token()).get("upcomingLateFee").isNull()).isTrue();

        Map<String, Object> past = new HashMap<>(Map.of("lateFeeType", "FLAT", "lateFeeAmount", "200",
                "remindersEnabled", true, "lateFeeEffectiveFrom", yesterday.toString()));
        send("PUT", SETTINGS, past, world.adminToken()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("lateFeeEffectiveFrom"));
        send("PUT", SETTINGS, Map.of("lateFeeType", "FLAT", "remindersEnabled", true), world.adminToken())
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("lateFeeAmount"));
        send("PUT", SETTINGS, Map.of("lateFeeType", "PERCENT", "lateFeePercent", "30", "remindersEnabled", true),
                world.adminToken()).andExpect(status().isBadRequest());
        send("PUT", SETTINGS, Map.of("lateFeeType", "NONE", "remindersEnabled", true, "reminderDays", List.of()),
                world.adminToken()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("reminderDays"));
        send("PUT", SETTINGS, Map.of("lateFeeType", "FLAT", "lateFeeAmount", "100", "lateFeeCap", "50",
                "remindersEnabled", true), world.adminToken()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("lateFeeCap"));
        send("PUT", SETTINGS, Map.of("lateFeeType", "NONE", "remindersEnabled", true), world.resident101Token())
                .andExpect(status().isForbidden());
        // Nothing changed; unchanged terms keep their start day.
        assertThat(withoutUpdatedAt(sendOk("GET", SETTINGS, null, world.adminToken()))).isEqualTo(withoutUpdatedAt(policy));
        JsonNode same = settings(Map.of("lateFeeType", "FLAT", "lateFeeAmount", "100", "remindersEnabled", false));
        assertThat(same.get("lateFeeEffectiveFrom").asString()).isEqualTo(today.toString());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE society_id = ? AND action = ?",
                Long.class, world.societyId(), "BILLING_SETTINGS_UPDATED")).isEqualTo(2);
    }

    // ------------------------------------------------------------------ reminders

    @Test
    void remindersGoOutOnTheScheduleDaysOnceAndOnlyInTheDaytime() throws Exception {
        settings(Map.of("lateFeeType", "FLAT", "lateFeeAmount", "100", "lateFeeGraceDays", 2, "remindersEnabled", true,
                "reminderDays", List.of(-3, 0, 2)));
        LocalDate due = today.plusDays(4);
        JsonNode issued = issue(world.flat101(), due, "3000");
        jobs.run();
        assertThat(reminders(issued)).isEmpty();

        moveTo(due.minusDays(3), LocalTime.of(7, 30));
        jobs.run();
        assertThat(reminders(issued)).as("not before 09:00").isEmpty();
        moveTo(due.minusDays(3), LocalTime.of(9, 15));
        jobs.run();
        jobs.run();
        assertThat(reminders(issued)).containsExactly(-3);
        assertThat(count(titles(world.resident101Token()), "Maintenance bill due in 3 days")).as("sent once").isOne();
        JsonNode reminder = notifications(world.resident101Token()).getFirst();
        assertThat(reminder.get("title").asString()).isEqualTo("Maintenance bill due in 3 days");
        assertThat(reminder.get("body").asString()).isEqualTo("₹3,000.00 for "
                + DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH).format(due.withDayOfMonth(1))
                + " is due on " + DAY.format(due) + ". Pay before " + DAY.format(due.plusDays(3))
                + " to avoid a late fee of ₹100.00.");
        assertThat(reminder.get("type").asString()).isEqualTo("MAINTENANCE_BILL");

        moveTo(due, LocalTime.of(20, 59));
        jobs.run();
        assertThat(reminders(issued)).containsExactly(-3, 0);
        assertThat(titles(world.resident101Token())).contains("Maintenance bill due today");

        pay(bill(issued, world.adminToken()), "3000", "CASH");
        moveTo(due.plusDays(2), LocalTime.of(12, 0));
        jobs.run();
        assertThat(reminders(issued)).as("paid bills get no reminder").containsExactly(-3, 0);
        assertThat(titles(world.resident101Token())).doesNotContain("Maintenance bill overdue");
        assertThat(titles(world.resident102Token())).doesNotContain("Maintenance bill due today");
    }

    @Test
    void noRemindersWhenTheSocietyTurnsThemOff() throws Exception {
        settings(Map.of("lateFeeType", "NONE", "remindersEnabled", false));
        LocalDate due = today.plusDays(1);
        JsonNode issued = issue(world.flat101(), due, "3000");
        moveTo(due, LocalTime.of(11, 0));
        jobs.run();
        assertThat(reminders(issued)).isEmpty();
        assertThat(titles(world.resident101Token())).doesNotContain("Maintenance bill due today");
    }

    // ------------------------------------------------------------------ receipts, history, dues, reconciliation

    @Test
    void everyPaymentHasAReceiptAlsoAsAPdf() throws Exception {
        JsonNode issued = issue(world.flat101(), today.plusDays(5), "4250");
        JsonNode first = pay(issued, "2000", "UPI");
        JsonNode payment = first.get("payments").get(0);
        assertThat(payment.get("receiptNumber").asString()).matches("W[A-Z0-9]+-MR-" + today.getYear() + "-1001");
        moveTo(today, LocalTime.of(11, 0));
        JsonNode second = pay(issued, "2250", "CASH");
        assertThat(second.get("payments").get(1).get("receiptNumber").asString()).endsWith("-1002");

        String receiptUrl = "/api/v1/maintenance-bills/receipts/" + payment.get("receiptId").asString();
        JsonNode receipt = sendOk("GET", receiptUrl, null, world.resident101Token());
        assertThat(receipt.get("receiptNumber").asString()).isEqualTo(payment.get("receiptNumber").asString());
        assertThat(amount(receipt, "amount")).isEqualTo("2000.00");
        assertThat(amount(receipt, "billTotal")).isEqualTo("4250.00");
        assertThat(amount(receipt, "balanceAfter")).isEqualTo("2250.00");
        assertThat(receipt.get("flatLabel").asString()).isEqualTo("A-101");
        assertThat(receipt.get("societyName").asString()).isEqualTo("Advanced Billing Society");
        assertThat(receipt.get("societyAddress").asString()).isEqualTo("1 MG Road, Pune, Maharashtra 411001");
        assertThat(receipt.get("receivedBy").asString()).isEqualTo("Society Admin");
        assertThat(receipt.get("payerName").isNull()).isTrue();
        assertThat(receipt.get("method").asString()).isEqualTo("UPI");
        assertThat(receipt.get("reference").asString()).isEqualTo("UPI-REF");
        send("GET", receiptUrl, null, world.resident102Token()).andExpect(status().isForbidden());
        send("GET", receiptUrl, null, world.guardToken()).andExpect(status().isForbidden());
        send("GET", "/api/v1/maintenance-bills/receipts/" + UUID.randomUUID(), null, world.adminToken())
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("BILL_RECEIPT_NOT_FOUND"));

        MvcResult pdf = send("GET", receiptUrl + "/pdf", null, world.resident101Token())
                .andExpect(status().isOk()).andReturn();
        assertThat(pdf.getResponse().getContentType()).isEqualTo("application/pdf");
        assertThat(pdf.getResponse().getHeader("Content-Disposition"))
                .contains("attachment", payment.get("receiptNumber").asString() + ".pdf");
        assertThat(pdf.getResponse().getHeader("Cache-Control")).contains("no-store");
        try (PDDocument document = Loader.loadPDF(pdf.getResponse().getContentAsByteArray())) {
            assertThat(new PDFTextStripper().getText(document))
                    .contains(payment.get("receiptNumber").asString(), "Rs. 2,000.00", "Flat A-101");
        }
        send("GET", receiptUrl + "/pdf", null, world.resident102Token()).andExpect(status().isForbidden());

        // Payment history: newest first; residents see their own flats only.
        JsonNode history = sendOk("GET", "/api/v1/maintenance-bills/payments", null, world.resident101Token());
        assertThat(history.get("content")).hasSize(2);
        assertThat(history.get("content").get(0).get("method").asString()).isEqualTo("CASH");
        assertThat(history.get("content").get(0).get("receiptNumber").asString()).endsWith("-1002");
        assertThat(history.get("content").get(1).get("billNumber").asString()).isEqualTo(issued.get("billNumber").asString());
        assertThat(sendOk("GET", "/api/v1/maintenance-bills/payments?method=UPI", null, world.resident101Token())
                .get("content")).hasSize(1);
        assertThat(sendOk("GET", "/api/v1/maintenance-bills/payments?from=" + today.plusDays(1), null,
                world.resident101Token()).get("content")).isEmpty();
        assertThat(sendOk("GET", "/api/v1/maintenance-bills/payments", null, world.resident102Token()).get("content"))
                .isEmpty();
        assertThat(sendOk("GET", "/api/v1/maintenance-bills/payments", null, world.adminToken()).get("content")).hasSize(2);
        send("GET", "/api/v1/maintenance-bills/payments", null, world.guardToken()).andExpect(status().isForbidden());
    }

    @Test
    void theOfficeSeesDuesFlatByFlatAndReconcilesThePeriod() throws Exception {
        LocalDate yesterday = today.minusDays(1);
        JsonNode paid = issue(world.flat101(), today.plusDays(5), "4250");
        pay(paid, "4250", "UPI");
        JsonNode overdue = issue(world.flat102(), yesterday, "999");
        // An "online" payment typed in by the office has no confirmed provider payment behind it.
        pay(overdue, "100", "ONLINE");
        issue(world.flat201(), today.plusDays(10), "500");

        JsonNode dues = sendOk("GET", "/api/v1/maintenance-bills/dues", null, world.adminToken());
        assertThat(amount(dues, "outstanding")).isEqualTo("1399.00");
        assertThat(amount(dues, "overdue")).isEqualTo("899.00");
        assertThat(amount(dues, "lateFees")).isEqualTo("0.00");
        assertThat(dues.get("flatsWithDues").asLong()).isEqualTo(2);
        JsonNode top = dues.get("flats").get("content").get(0);
        assertThat(top.get("flat").get("label").asString()).isEqualTo("A-102");
        assertThat(amount(top, "outstanding")).isEqualTo("899.00");
        assertThat(amount(top, "overdue")).isEqualTo("899.00");
        assertThat(top.get("unpaidBills").asLong()).isEqualTo(1);
        assertThat(top.get("oldestDueDate").asString()).isEqualTo(yesterday.toString());
        assertThat(dues.get("flats").get("content").get(1).get("flat").get("label").asString()).isEqualTo("A-201");
        assertThat(sendOk("GET", "/api/v1/maintenance-bills/dues?towerId=" + UUID.randomUUID(), null, world.adminToken())
                .get("flatsWithDues").asLong()).isZero();
        send("GET", "/api/v1/maintenance-bills/dues", null, world.resident101Token()).andExpect(status().isForbidden());

        JsonNode report = sendOk("GET", "/api/v1/maintenance-bills/reconciliation?from=" + yesterday + "&to=" + today,
                null, world.adminToken());
        assertThat(report.get("billsIssued").asLong()).isEqualTo(3);
        assertThat(amount(report, "billed")).isEqualTo("5749.00");
        assertThat(amount(report, "collectedTotal")).isEqualTo("4350.00");
        Map<String, String> byMethod = new HashMap<>();
        report.get("collected").forEach(m -> byMethod.put(m.get("method").asString(), m.get("amount").get("amount").asString()));
        assertThat(byMethod).containsExactlyInAnyOrderEntriesOf(Map.of("UPI", "4250.00", "ONLINE", "100.00"));
        assertThat(report.get("online").get("paidOrders").asLong()).isZero();
        assertThat(report.get("mismatches")).hasSize(1);
        assertThat(report.get("mismatches").get(0).get("type").asString()).isEqualTo("PAYMENT_WITHOUT_ORDER");
        assertThat(report.get("mismatches").get(0).get("billId").asString()).isEqualTo(overdue.get("id").asString());

        send("GET", "/api/v1/maintenance-bills/reconciliation?from=" + today + "&to=" + yesterday, null, world.adminToken())
                .andExpect(status().isBadRequest());
        send("GET", "/api/v1/maintenance-bills/reconciliation?from=" + today.minusDays(400), null, world.adminToken())
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ society isolation

    @Test
    void anotherSocietySeesNoneOfItAndKeepsItsOwnPolicy() throws Exception {
        World other = worlds().build("Other Billing Society");
        settings(Map.of("lateFeeType", "FLAT", "lateFeeAmount", "100", "remindersEnabled", false));
        JsonNode mine = issue(world.flat101(), today, "1000");
        String paymentId = pay(mine, "400", "CASH").get("payments").get(0).get("id").asString();
        String receiptId = bill(mine, world.adminToken()).get("payments").get(0).get("receiptId").asString();
        JsonNode theirs = sendOk("POST", "/api/v1/maintenance-bills", Map.of("flatId", other.flat101(), "period",
                today.withDayOfMonth(1).toString(), "dueDate", today.toString(), "lines",
                List.of(Map.of("label", "Maintenance", "amount", "700"))), other.adminToken());

        // The job applies each society's own policy: the other society never set one.
        moveTo(today.plusDays(1), LocalTime.of(10, 0));
        jobs.run();
        assertThat(lateFees(mine)).isOne();
        assertThat(lateFees(theirs)).isZero();
        String feeId = bill(mine, world.adminToken()).get("lateFees").get(0).get("id").asString();

        String receipt = "/api/v1/maintenance-bills/receipts/" + receiptId;
        for (String token : List.of(other.adminToken(), other.guardToken(), other.resident101Token())) {
            for (String url : List.of(receipt, receipt + "/pdf")) {
                assertThat(send("GET", url, null, token).andReturn().getResponse().getStatus()).as("GET %s", url).isIn(403, 404);
            }
        }
        send("GET", receipt, null, other.adminToken()).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BILL_RECEIPT_NOT_FOUND"));
        send("POST", "/api/v1/maintenance-bills/late-fees/" + feeId + "/waive", Map.of("note", "Not yours"), other.adminToken())
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("BILL_LATE_FEE_NOT_FOUND"));
        assertThat(bill(mine, world.adminToken()).get("lateFees").get(0).get("status").asString()).isEqualTo("ACTIVE");

        // Reports and history of the other society hold only its own bill.
        JsonNode history = sendOk("GET", "/api/v1/maintenance-bills/payments", null, other.adminToken());
        assertThat(history.get("content").valueStream().map(p -> p.get("id").asString()).toList()).doesNotContain(paymentId);
        JsonNode dues = sendOk("GET", "/api/v1/maintenance-bills/dues", null, other.adminToken());
        assertThat(amount(dues, "outstanding")).isEqualTo("700.00");
        assertThat(amount(dues, "lateFees")).isEqualTo("0.00");
        assertThat(dues.get("flatsWithDues").asLong()).isOne();
        JsonNode report = sendOk("GET", "/api/v1/maintenance-bills/reconciliation?from=" + today + "&to=" + today.plusDays(1),
                null, other.adminToken());
        assertThat(report.get("billsIssued").asLong()).isOne();
        assertThat(amount(report, "billed")).isEqualTo("700.00");
        assertThat(amount(report, "collectedTotal")).isEqualTo("0.00");
        assertThat(amount(report, "lateFeesCharged")).isEqualTo("0.00");

        // Each office reads and changes only its own settings.
        assertThat(sendOk("GET", SETTINGS, null, other.adminToken()).get("lateFeeType").asString()).isEqualTo("NONE");
        sendOk("PUT", SETTINGS, Map.of("lateFeeType", "FLAT", "lateFeeAmount", "300", "remindersEnabled", false),
                other.adminToken());
        assertThat(amount(sendOk("GET", SETTINGS, null, world.adminToken()), "lateFeeAmount")).isEqualTo("100.00");
    }
}
