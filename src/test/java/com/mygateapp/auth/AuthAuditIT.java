package com.mygateapp.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.World;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Authentication audit events: written for successes and refusals (whose transaction rolls back), carry society,
 * role, masked mobile and device, never OTPs or tokens, and stay out of the admin's default audit view.
 */
class AuthAuditIT extends IntegrationTest {

    @Autowired
    JdbcTemplate jdbc;

    World world;

    @BeforeEach
    void setUp() throws Exception {
        world = worlds().build("Audit Heights");
    }

    @Test
    void loginRefreshAndLogoutAreAuditedWithSocietyRoleAndDevice() throws Exception {
        String mobile = world.resident102Mobile();
        UUID userId = jdbc.queryForObject("SELECT id FROM users WHERE mobile = ?", UUID.class, mobile);
        postJson("/api/v1/auth/request-otp", Map.of("mobile", mobile), null).andExpect(status().isOk());
        JsonNode tokens = body(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/v1/auth/verify-otp")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .header("X-App-Version", "1.4.0")
                        .header("X-Device-Platform", "ANDROID")
                        .content(json(Map.of("mobile", mobile, "otp", OTP))))
                .andExpect(status().isOk()).andReturn());
        String refresh = tokens.get("refreshToken").asString();
        JsonNode rotated = body(postJson("/api/v1/auth/refresh", Map.of("refreshToken", refresh), null)
                .andExpect(status().isOk()).andReturn());
        // Replaying the old refresh token is theft: the session is revoked and that is audited.
        postJson("/api/v1/auth/refresh", Map.of("refreshToken", refresh), null).andExpect(status().isUnauthorized());
        postJson("/api/v1/auth/logout", Map.of("refreshToken", rotated.get("refreshToken").asString()), null)
                .andExpect(status().isNoContent());

        awaitCount(userId, "TOKEN_REUSE_DETECTED", 1);
        awaitCount(userId, "TOKEN_REFRESHED", 1);
        awaitCount(userId, "LOGIN_SUCCESS", 2);
        List<Map<String, Object>> rows = rows(userId);
        List<String> actions = rows.stream().map(r -> (String) r.get("action")).toList();
        assertThat(actions).contains("OTP_REQUESTED", "LOGIN_SUCCESS", "TOKEN_REFRESHED", "TOKEN_REUSE_DETECTED");
        Map<String, Object> login = rows.stream().filter(r -> "LOGIN_SUCCESS".equals(r.get("action")))
                .reduce((first, second) -> second).orElseThrow();
        assertThat(login.get("society_id")).isEqualTo(world.societyId());
        assertThat(login.get("entity_type")).isEqualTo("AUTH");
        assertThat((String) login.get("details"))
                .contains("\"role\":\"RESIDENT\"")
                .contains("SafeGate/1.4.0 (ANDROID)")
                .contains("******" + mobile.substring(6))
                .doesNotContain(mobile)
                .doesNotContain(OTP)
                .doesNotContain(refresh);
    }

    @Test
    void wrongCodesLockoutsAndRefusedNumbersAreAudited() throws Exception {
        String mobile = world.resident102Mobile();
        UUID userId = jdbc.queryForObject("SELECT id FROM users WHERE mobile = ?", UUID.class, mobile);
        postJson("/api/v1/auth/request-otp", Map.of("mobile", mobile), null).andExpect(status().isOk());
        for (int i = 0; i < 5; i++) {
            postJson("/api/v1/auth/verify-otp", Map.of("mobile", mobile, "otp", "000000"), null)
                    .andExpect(status().isBadRequest());
        }
        // The sixth guess hits the lock even with the right code.
        postJson("/api/v1/auth/verify-otp", Map.of("mobile", mobile, "otp", OTP), null).andExpect(status().isBadRequest());

        awaitCount(userId, "OTP_VERIFY_FAILED", 4);
        awaitCount(userId, "ACCOUNT_LOCKED", 2);
        List<Map<String, Object>> rows = rows(userId);
        assertThat(rows).filteredOn(r -> "OTP_VERIFY_FAILED".equals(r.get("action"))).hasSize(4);
        assertThat(rows).anySatisfy(r -> {
            assertThat(r.get("action")).isEqualTo("ACCOUNT_LOCKED");
            assertThat((String) r.get("summary")).contains("OTP_LOCKED");
        });

        // An inactive account is refused, and the refusal is recorded although the request failed.
        jdbc.update("UPDATE users SET status = 'INACTIVE' WHERE id = ?", userId);
        postJson("/api/v1/auth/request-otp", Map.of("mobile", mobile), null).andExpect(status().isForbidden());
        awaitCount(userId, "OTP_REQUEST_REFUSED", 1);
    }

    @Test
    void authEventsStayOutOfTheDefaultAuditViewButCanBeAskedFor() throws Exception {
        worlds().login(world.resident102Mobile());
        UUID userId = jdbc.queryForObject("SELECT id FROM users WHERE mobile = ?", UUID.class, world.resident102Mobile());
        awaitCount(userId, "LOGIN_SUCCESS", 2);

        JsonNode all = sendOk("GET", "/api/v1/audit-logs?size=100", null, world.adminToken());
        assertThat(all.get("content").valueStream().map(n -> n.get("entityType").asString())).doesNotContain("AUTH");

        JsonNode auth = sendOk("GET", "/api/v1/audit-logs?entityType=AUTH&size=100", null, world.adminToken());
        assertThat(auth.get("content").valueStream().map(n -> n.get("action").asString())).contains("LOGIN_SUCCESS");

        JsonNode byAction = sendOk("GET", "/api/v1/audit-logs?action=LOGIN_SUCCESS&size=100", null, world.adminToken());
        assertThat(byAction.get("content").size()).isPositive();

        // A resident cannot read the audit log at all.
        send("GET", "/api/v1/audit-logs?entityType=AUTH", null, world.resident101Token()).andExpect(status().isForbidden());
    }

    // Auth events are written asynchronously after the request's transaction ends.

    private List<Map<String, Object>> rows(UUID userId) {
        return jdbc.queryForList(
                "SELECT * FROM audit_logs WHERE entity_type = 'AUTH' AND actor_user_id = ? ORDER BY occurred_at", userId);
    }

    private void awaitCount(UUID userId, String action, int atLeast) throws InterruptedException {
        await(() -> {
            Integer n = jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE actor_user_id = ? AND action = ?",
                    Integer.class, userId, action);
            return n != null && n >= atLeast ? n : null;
        });
    }

    private static <T> T await(Supplier<T> probe) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        T value = probe.get();
        while (value == null && Instant.now().isBefore(deadline)) {
            Thread.sleep(50);
            value = probe.get();
        }
        if (value == null) {
            throw new AssertionError("Timed out waiting for the audit rows");
        }
        return value;
    }
}
