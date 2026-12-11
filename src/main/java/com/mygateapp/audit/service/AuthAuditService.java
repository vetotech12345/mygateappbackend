package com.mygateapp.audit.service;

import com.mygateapp.audit.entity.AuditLog;
import com.mygateapp.audit.repository.AuditLogRepository;
import com.mygateapp.common.MobileNumbers;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.ObjectMapper;

/**
 * Authentication audit trail (OTP requested, verified or refused, login, lockout, token refresh, session expiry,
 * logout) in {@code audit_logs} with entity type {@value #ENTITY_TYPE}.
 *
 * <p>Events are captured on the request thread (IP, device headers) and written after the surrounding transaction
 * ends, on another thread and in their own transaction: a refused login (whose transaction rolls back) is still
 * recorded, a new account's first login is written after the account exists, and a login never waits for a second
 * database connection. Writing is best effort: a failure is logged, never shown to the user.
 *
 * <p>Never recorded: OTP codes, tokens, full mobile numbers (masked to the last 4 digits).
 */
@Service
public class AuthAuditService {

    public static final String ENTITY_TYPE = "AUTH";

    public enum Event {
        OTP_REQUESTED("OTP requested"),
        OTP_REQUEST_REFUSED("OTP request refused"),
        OTP_VERIFY_FAILED("OTP verification failed"),
        ACCOUNT_LOCKED("Too many wrong codes: code locked"),
        LOGIN_SUCCESS("Signed in with OTP"),
        LOGIN_FAILURE("Sign-in refused"),
        TOKEN_REFRESHED("Session refreshed"),
        TOKEN_REUSE_DETECTED("Refresh token reused: session revoked"),
        SESSION_EXPIRED("Session expired"),
        SESSION_REVOKED("Session ended by the server"),
        LOGOUT("Signed out");

        private final String summary;

        Event(String summary) {
            this.summary = summary;
        }

        public String summary() {
            return summary;
        }
    }

    /** Captured on the request thread. */
    public record AuthEvent(Event event, UUID userId, String maskedMobile, String reason, Map<String, Object> details,
                            String ipAddress, String device, Instant occurredAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(AuthAuditService.class);
    private static final int MAX_DEVICE = 120;

    private final ApplicationEventPublisher publisher;
    private final AuditLogRepository repository;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public AuthAuditService(ApplicationEventPublisher publisher, AuditLogRepository repository, JdbcTemplate jdbc,
                            ObjectMapper objectMapper, PlatformTransactionManager transactionManager, Clock clock) {
        this.publisher = publisher;
        this.repository = repository;
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** Records an event; {@code mobile} (national digits) is masked, {@code reason} is an error code or similar. */
    public void record(Event event, UUID userId, String mobile, String reason, Map<String, ?> details) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (details != null) {
            details.forEach((k, v) -> {
                if (v != null) {
                    copy.put(k, v instanceof UUID ? v.toString() : v);
                }
            });
        }
        String ip = null;
        String device = null;
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            ip = request.getRemoteAddr();
            device = device(request);
        }
        publisher.publishEvent(new AuthEvent(event, userId, mobile == null ? null : MobileNumbers.mask(mobile), reason,
                copy, ip, device, clock.instant()));
    }

    /**
     * "SafeGate/1.4.0 (ANDROID)" from the app's {@code X-App-Version} / {@code X-Device-Platform} headers, else the
     * User-Agent. Truncated; never contains identifiers the user did not send.
     */
    static String device(HttpServletRequest request) {
        String version = request.getHeader("X-App-Version");
        String platform = request.getHeader("X-Device-Platform");
        String value;
        if (version != null || platform != null) {
            value = "SafeGate/" + (version == null ? "?" : version) + (platform == null ? "" : " (" + platform + ")");
        } else {
            value = request.getHeader(HttpHeaders.USER_AGENT);
        }
        if (value == null) {
            return null;
        }
        value = value.replaceAll("[\\r\\n\\t]", " ").trim();
        return value.length() > MAX_DEVICE ? value.substring(0, MAX_DEVICE) : value;
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMPLETION, fallbackExecution = true)
    public void write(AuthEvent event) {
        try {
            transactions.executeWithoutResult(status -> persist(event));
        } catch (RuntimeException e) {
            log.warn("Could not write the auth audit event {}: {}", event.event(), e.getClass().getSimpleName());
        }
    }

    void persist(AuthEvent event) {
        AuditLog entry = new AuditLog();
        Map<String, Object> details = new LinkedHashMap<>();
        UUID societyId = null;
        if (event.userId() != null && userExists(event.userId())) {
            entry.setActorUserId(event.userId());
            entry.setActorName(displayName(event.userId()));
            Membership membership = membership(event.userId());
            if (membership != null) {
                societyId = membership.societyId();
                details.put("role", membership.role());
            }
            List<String> platformRoles = jdbc.queryForList(
                    "SELECT role_code FROM user_roles WHERE user_id = ? ORDER BY role_code", String.class, event.userId());
            if (!platformRoles.isEmpty()) {
                details.put("platformRoles", platformRoles);
            }
        }
        if (event.maskedMobile() != null) {
            details.put("mobile", event.maskedMobile());
        }
        if (event.reason() != null) {
            details.put("reason", event.reason());
        }
        if (event.device() != null) {
            details.put("device", event.device());
        }
        details.putAll(event.details());
        entry.setSocietyId(societyId);
        entry.setAction(event.event().name());
        entry.setEntityType(ENTITY_TYPE);
        entry.setEntityId(entry.getActorUserId());
        entry.setSummary(event.event().summary() + (event.reason() != null ? " (" + event.reason() + ")" : ""));
        entry.setDetails(details.isEmpty() ? null : objectMapper.writeValueAsString(details));
        entry.setIpAddress(event.ipAddress() == null || event.ipAddress().length() <= 45 ? event.ipAddress()
                : event.ipAddress().substring(0, 45));
        entry.setOccurredAt(event.occurredAt());
        repository.save(entry);
    }

    private record Membership(UUID societyId, String role) {
    }

    private boolean userExists(UUID userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM users WHERE id = ?)",
                Boolean.class, userId));
    }

    private String displayName(UUID userId) {
        List<String> names = jdbc.queryForList("SELECT name FROM users WHERE id = ?", String.class, userId);
        String name = names.isEmpty() ? null : names.getFirst();
        return name == null ? null : name.length() <= 80 ? name : name.substring(0, 80);
    }

    /** The user's active society (oldest membership first), or a pending one; null for platform-only users. */
    private Membership membership(UUID userId) {
        List<Membership> rows = jdbc.query("""
                SELECT society_id, role_code FROM society_memberships
                WHERE user_id = ? AND status IN ('ACTIVE', 'PENDING')
                ORDER BY CASE status WHEN 'ACTIVE' THEN 0 ELSE 1 END, created_at
                LIMIT 1
                """, (rs, i) -> new Membership(rs.getObject(1, UUID.class), rs.getString(2)), userId);
        return rows.isEmpty() ? null : rows.getFirst();
    }
}
