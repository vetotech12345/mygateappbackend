package com.mygateapp.complaints;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mygateapp.support.IntegrationTest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Upgrade path of V24 (complaint chat): comments written before the chat existed are numbered in the order they were
 * written, get the side that wrote them, and the flat's current residents start with them read. V25 lets a backend from
 * before V24 (after a rolled-back deploy) keep adding comments. Runs in a throw-away database inside the test container.
 */
class ComplaintChatMigrationIT extends IntegrationTest {

    @Autowired
    PostgreSQLContainer postgres;

    @Autowired
    JdbcTemplate mainJdbc;

    @Test
    void commentsWrittenBeforeTheChatJoinItInOrder() {
        String database = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        mainJdbc.execute("CREATE DATABASE " + database);
        try {
            String url = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/" + database;
            DriverManagerDataSource dataSource = new DriverManagerDataSource(url, postgres.getUsername(), postgres.getPassword());
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                    .target(MigrationVersion.fromVersion("23")).load().migrate();

            UUID society = UUID.randomUUID();
            UUID tower = UUID.randomUUID();
            UUID flat = UUID.randomUUID();
            UUID aarav = user(jdbc, "9876500001", "Aarav Mehta");
            UUID kiran = user(jdbc, "9876500002", "Kiran Rao");
            UUID sana = user(jdbc, "9876500003", "Sana Office");
            jdbc.update("INSERT INTO societies (id, code, name, address_line1, city, state, pin_code, country, status, "
                    + "created_at, updated_at) VALUES (?, 'CHATUP', 'Chat Upgrade', '1 Road', 'Pune', 'MH', '411001', "
                    + "'India', 'ACTIVE', now(), now())", society);
            jdbc.update("INSERT INTO towers (id, society_id, code, name, status, created_at, updated_at) "
                    + "VALUES (?, ?, 'A', 'Tower A', 'ACTIVE', now(), now())", tower, society);
            jdbc.update("INSERT INTO flats (id, society_id, tower_id, floor_number, flat_number, status, created_at, updated_at) "
                    + "VALUES (?, ?, ?, 1, '101', 'ACTIVE', now(), now())", flat, society, tower);
            String membership = "INSERT INTO flat_memberships (id, society_id, flat_id, user_id, occupancy_type, status, "
                    + "created_at, updated_at) VALUES (gen_random_uuid(), ?, ?, ?, 'OWNER', ?, now(), now())";
            jdbc.update(membership, society, flat, aarav, "ACTIVE");
            jdbc.update(membership, society, flat, kiran, "ENDED");

            UUID complaint = UUID.randomUUID();
            UUID quiet = UUID.randomUUID();
            String raise = "INSERT INTO complaints (id, society_id, flat_id, raised_by, ticket_number, category, title, "
                    + "description, status, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'PLUMBING', 'Tap leaking', "
                    + "'The kitchen tap is leaking.', 'IN_PROGRESS', now(), now())";
            jdbc.update(raise, complaint, society, flat, aarav, "CMP-1001");
            jdbc.update(raise, quiet, society, flat, aarav, "CMP-1002");
            Instant start = Instant.parse("2026-11-01T04:00:00Z");
            // Inserted out of order on purpose: the numbers follow the time they were written.
            UUID note = comment(jdbc, complaint, sana, "Vendor called", true, start.plusSeconds(3 * 3600));
            UUID reply = comment(jdbc, complaint, sana, "We will check today", false, start.plusSeconds(3600));
            UUID thanks = comment(jdbc, complaint, aarav, "Thanks", false, start.plusSeconds(2 * 3600));
            UUID former = comment(jdbc, complaint, kiran, "Still leaking", false, start.plusSeconds(4 * 3600));

            Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

            assertThat(row(jdbc, reply)).containsEntry("message_no", 1).containsEntry("author_side", "OFFICE");
            assertThat(row(jdbc, thanks)).containsEntry("message_no", 2).containsEntry("author_side", "RESIDENT");
            assertThat(row(jdbc, note)).containsEntry("message_no", 3).containsEntry("author_side", "OFFICE");
            assertThat(row(jdbc, former)).as("an earlier resident of the flat wrote for the flat")
                    .containsEntry("message_no", 4).containsEntry("author_side", "RESIDENT");
            assertThat(row(jdbc, reply)).containsEntry("body", "We will check today").containsEntry("internal", false);

            // The flat's current resident starts with the old conversation read; nobody else gets a read position.
            assertThat(jdbc.queryForList("SELECT user_id, side, read_no FROM complaint_chat_reads WHERE complaint_id = ?",
                    complaint)).containsExactly(Map.of("user_id", aarav, "side", "RESIDENT", "read_no", 4));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM complaint_chat_reads WHERE complaint_id = ?", Integer.class,
                    quiet)).isZero();

            // Messages are never changed, and numbers stay unique per complaint.
            assertThatThrownBy(() -> jdbc.update("UPDATE complaint_comments SET body = 'Edited' WHERE id = ?", reply))
                    .isInstanceOf(DataAccessException.class);
            assertThatThrownBy(() -> jdbc.update("INSERT INTO complaint_comments (id, complaint_id, message_no, author_id, "
                    + "author_name, author_side, body, internal, created_at) VALUES (gen_random_uuid(), ?, 4, ?, 'Sana', "
                    + "'OFFICE', 'Duplicate number', false, now())", complaint, sana))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> jdbc.update("INSERT INTO complaint_comments (id, complaint_id, message_no, author_id, "
                    + "author_name, author_side, body, internal, created_at) VALUES (gen_random_uuid(), ?, 5, ?, 'Sana', "
                    + "'GUARD', 'Unknown side', false, now())", complaint, sana))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(jdbc.queryForList("SELECT message_no FROM complaint_comments WHERE complaint_id = ? ORDER BY 1",
                    Integer.class, complaint)).isEqualTo(List.of(1, 2, 3, 4));

            // A backend from before V24 inserts without number or side (the helper does the same): V25 fills them in.
            UUID later = comment(jdbc, complaint, aarav, "Still dripping", false, start.plusSeconds(5 * 3600));
            UUID booked = comment(jdbc, complaint, sana, "Plumber booked", true, start.plusSeconds(6 * 3600));
            UUID answer = comment(jdbc, complaint, sana, "The plumber comes at 4", false, start.plusSeconds(7 * 3600));
            UUID first = comment(jdbc, quiet, aarav, "Hello?", false, start);
            assertThat(row(jdbc, later)).containsEntry("message_no", 5).containsEntry("author_side", "RESIDENT");
            assertThat(row(jdbc, booked)).containsEntry("message_no", 6).containsEntry("author_side", "OFFICE");
            assertThat(row(jdbc, answer)).containsEntry("message_no", 7).containsEntry("author_side", "OFFICE");
            assertThat(row(jdbc, first)).containsEntry("message_no", 1).containsEntry("author_side", "RESIDENT");
            // Rows of the current backend, which sets both, are left as they are.
            UUID given = UUID.randomUUID();
            jdbc.update("INSERT INTO complaint_comments (id, complaint_id, message_no, author_id, author_name, author_side, "
                    + "body, internal, created_at) VALUES (?, ?, 9, ?, 'Aarav', 'OFFICE', 'Set by the app', false, now())",
                    given, complaint, aarav);
            assertThat(row(jdbc, given)).containsEntry("message_no", 9).containsEntry("author_side", "OFFICE");
        } finally {
            mainJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private static UUID user(JdbcTemplate jdbc, String mobile, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, country_code, mobile, name, status, created_at, updated_at) "
                + "VALUES (?, '+91', ?, ?, 'ACTIVE', now(), now())", id, mobile, name);
        return id;
    }

    private static UUID comment(JdbcTemplate jdbc, UUID complaint, UUID author, String body, boolean internal, Instant at) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO complaint_comments (id, complaint_id, author_id, author_name, body, internal, created_at) "
                + "VALUES (?, ?, ?, 'Someone', ?, ?, ?)", id, complaint, author, body, internal, Timestamp.from(at));
        return id;
    }

    private static Map<String, Object> row(JdbcTemplate jdbc, UUID id) {
        return jdbc.queryForMap("SELECT message_no, author_side, body, internal FROM complaint_comments WHERE id = ?", id);
    }
}
