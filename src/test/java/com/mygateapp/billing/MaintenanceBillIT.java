package com.mygateapp.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.MutableClock;
import com.mygateapp.support.World;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** Maintenance bills with the JSON shapes the Flutter app parses (docs/AMENITY_BILLING_API.md). */
class MaintenanceBillIT extends IntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Autowired
    MutableClock clock;

    World world;
    LocalDate today;
    LocalDate thisMonth;

    @BeforeEach
    void setUp() throws Exception {
        world = worlds().build("Billing Society");
        today = clock.instant().atZone(IST).toLocalDate();
        thisMonth = today.withDayOfMonth(1);
    }

    private JsonNode issue(Object flatId, LocalDate period, LocalDate due, String... amounts) throws Exception {
        List<Map<String, Object>> lines = new java.util.ArrayList<>();
        for (int i = 0; i < amounts.length; i++) {
            lines.add(Map.of("label", i == 0 ? "Maintenance" : "Sinking fund", "amount", amounts[i]));
        }
        return sendOk("POST", "/api/v1/maintenance-bills",
                Map.of("flatId", flatId, "period", period.toString(), "dueDate", due.toString(), "lines", lines),
                world.adminToken());
    }

    private List<String> notificationTypes(String token) throws Exception {
        JsonNode page = sendOk("GET", "/api/v1/notifications?size=50", null, token);
        return StreamSupport.stream(page.get("content").spliterator(), false).map(n -> n.get("type").asString()).toList();
    }

    @Test
    void residentSeesBillsAndTheSummary() throws Exception {
        // Last month: overdue. This month: due later. Flat 102 has its own bill.
        JsonNode overdue = issue(world.flat101(), thisMonth.minusMonths(1), today.minusDays(1), "3750", "500");
        JsonNode current = issue(world.flat101(), thisMonth, today.plusDays(10), "3750.50");
        issue(world.flat102(), thisMonth, today.plusDays(10), "999");

        assertThat(overdue.get("billNumber").asString()).endsWith("/" + thisMonth.minusMonths(1).toString().substring(0, 7) + "/A-101");
        assertThat(overdue.get("flat").get("tower").asString()).isEqualTo("A");
        assertThat(overdue.get("period").asString()).isEqualTo(thisMonth.minusMonths(1).toString());
        assertThat(overdue.get("dueDate").asString()).isEqualTo(today.minusDays(1).toString());
        assertThat(overdue.get("issuedAt").isNull()).isFalse();
        assertThat(overdue.get("lines")).hasSize(2);
        assertThat(overdue.get("lines").get(1).get("amount").get("amount").asString()).isEqualTo("500.00");
        assertThat(overdue.get("total").get("amount").asString()).isEqualTo("4250.00");
        assertThat(overdue.get("paid").get("amount").asString()).isEqualTo("0.00");
        assertThat(overdue.get("status").asString()).isEqualTo("UNPAID");
        assertThat(overdue.get("payments")).isEmpty();
        assertThat(notificationTypes(world.resident101Token())).contains("MAINTENANCE_BILL");

        JsonNode summary = sendOk("GET", "/api/v1/maintenance-bills/summary", null, world.resident101Token());
        assertThat(summary.get("outstanding").get("amount").asString()).isEqualTo("8000.50");
        assertThat(summary.get("outstanding").get("currency").asString()).isEqualTo("INR");
        assertThat(summary.get("overdueCount").asLong()).isEqualTo(1);
        assertThat(summary.get("nextDueDate").asString()).isEqualTo(today.plusDays(10).toString());

        JsonNode due = sendOk("GET", "/api/v1/maintenance-bills?scope=DUE", null, world.resident101Token());
        assertThat(due.get("content")).hasSize(2);
        assertThat(due.get("content").get(0).get("id").asString()).as("oldest due date first")
                .isEqualTo(overdue.get("id").asString());
        assertThat(sendOk("GET", "/api/v1/maintenance-bills?scope=PAID", null, world.resident101Token()).get("content"))
                .isEmpty();
        assertThat(sendOk("GET", "/api/v1/maintenance-bills?scope=DUE", null, world.adminToken()).get("content")).hasSize(3);

        send("GET", "/api/v1/maintenance-bills/" + current.get("id").asString(), null, world.resident102Token())
                .andExpect(status().isForbidden());
        send("GET", "/api/v1/maintenance-bills", null, world.guardToken()).andExpect(status().isForbidden());
    }

    @Test
    void officeRecordsPaymentsAndWaives() throws Exception {
        String id = issue(world.flat101(), thisMonth, today.plusDays(5), "3750", "500").get("id").asString();

        send("POST", "/api/v1/maintenance-bills/" + id + "/payments", Map.of("amount", "5000", "method", "UPI"),
                world.adminToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("amount"));
        send("POST", "/api/v1/maintenance-bills/" + id + "/payments", Map.of("amount", "100", "method", "UPI"),
                world.resident101Token())
                .andExpect(status().isForbidden());

        JsonNode partial = sendOk("POST", "/api/v1/maintenance-bills/" + id + "/payments",
                Map.of("amount", "2000", "method", "UPI", "reference", "UPI 4321 8765"), world.adminToken());
        assertThat(partial.get("status").asString()).isEqualTo("PARTIALLY_PAID");
        assertThat(partial.get("paid").get("amount").asString()).isEqualTo("2000.00");
        assertThat(partial.get("payments")).hasSize(1);
        JsonNode payment = partial.get("payments").get(0);
        assertThat(payment.get("id").isNull()).isFalse();
        assertThat(payment.get("method").asString()).isEqualTo("UPI");
        assertThat(payment.get("reference").asString()).isEqualTo("UPI 4321 8765");
        assertThat(payment.get("paidAt").isNull()).isFalse();
        assertThat(sendOk("GET", "/api/v1/maintenance-bills/summary", null, world.resident101Token())
                .get("outstanding").get("amount").asString()).isEqualTo("2250.00");

        JsonNode paid = sendOk("POST", "/api/v1/maintenance-bills/" + id + "/payments",
                Map.of("amount", "2250", "method", "BANK_TRANSFER"), world.adminToken());
        assertThat(paid.get("status").asString()).isEqualTo("PAID");
        assertThat(sendOk("GET", "/api/v1/maintenance-bills?scope=PAID", null, world.resident101Token()).get("content"))
                .hasSize(1);
        send("POST", "/api/v1/maintenance-bills/" + id + "/payments", Map.of("amount", "1", "method", "CASH"),
                world.adminToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BILL_SETTLED"));

        JsonNode summary = sendOk("GET", "/api/v1/maintenance-bills/summary", null, world.resident101Token());
        assertThat(summary.get("outstanding").get("amount").asString()).isEqualTo("0.00");
        assertThat(summary.get("overdueCount").asLong()).isZero();
        assertThat(summary.get("nextDueDate").isNull()).isTrue();

        String other = issue(world.flat102(), thisMonth, today.plusDays(5), "1200").get("id").asString();
        JsonNode waived = sendOk("POST", "/api/v1/maintenance-bills/" + other + "/waive",
                Map.of("note", "Waived by the committee"), world.adminToken());
        assertThat(waived.get("status").asString()).isEqualTo("WAIVED");
        assertThat(waived.get("note").asString()).isEqualTo("Waived by the committee");
    }

    @Test
    void issueValidation() throws Exception {
        issue(world.flat101(), thisMonth, today.plusDays(5), "1000");
        send("POST", "/api/v1/maintenance-bills", Map.of("flatId", world.flat101(), "period", thisMonth.toString(),
                        "dueDate", today.plusDays(5).toString(), "lines", List.of(Map.of("label", "Maintenance", "amount", "1000"))),
                world.adminToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BILL_ALREADY_ISSUED"));
        send("POST", "/api/v1/maintenance-bills", Map.of("flatId", world.flat102(), "period", thisMonth.plusDays(1).toString(),
                        "dueDate", today.plusDays(5).toString(), "lines", List.of(Map.of("label", "Maintenance", "amount", "1000"))),
                world.adminToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("period"));
        send("POST", "/api/v1/maintenance-bills", Map.of("flatId", world.flat102(), "period", thisMonth.toString(),
                        "dueDate", today.plusDays(5).toString(), "lines", List.of()),
                world.adminToken())
                .andExpect(status().isBadRequest());
        send("POST", "/api/v1/maintenance-bills", Map.of("flatId", world.flat102(), "period", thisMonth.toString(),
                        "dueDate", today.plusDays(5).toString(), "lines", List.of(Map.of("label", "Maintenance", "amount", "1000"))),
                world.resident101Token())
                .andExpect(status().isForbidden());

        // Another society's admin cannot bill this flat.
        World other = worlds().build("Other Billing Society");
        send("POST", "/api/v1/maintenance-bills", Map.of("flatId", world.flat102(), "period", thisMonth.toString(),
                        "dueDate", today.plusDays(5).toString(), "lines", List.of(Map.of("label", "Maintenance", "amount", "1000"))),
                other.adminToken())
                .andExpect(status().isNotFound());
    }
}
