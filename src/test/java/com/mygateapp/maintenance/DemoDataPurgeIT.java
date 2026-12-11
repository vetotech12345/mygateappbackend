package com.mygateapp.maintenance;

import static org.assertj.core.api.Assertions.assertThat;

import com.mygateapp.support.IntegrationTest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * {@code scripts/cleanup/purge_demo_data.sql} against the real schema and real demo data, run with psql in a throw-away
 * database inside the test container: two demo societies from {@code scripts/seed/seed_demo_societies.sql} next to a
 * "real" society built by the same seed (other code, names and phone numbers), which shares one resident with them.
 * The dry run and every refused run must change nothing; the confirmed run must remove the demo societies and their
 * own accounts and leave the real society, row for row, and the shared resident alone.
 */
class DemoDataPurgeIT extends IntegrationTest {

    private static final Path SEED = Path.of("scripts/seed/seed_demo_societies.sql");
    private static final Path PURGE = Path.of("scripts/cleanup/purge_demo_data.sql");

    @Autowired
    PostgreSQLContainer postgres;

    @Autowired
    JdbcTemplate mainJdbc;

    @Test
    void removesTheDemoSocietiesAndNothingElse() throws Exception {
        String database = "purge_" + UUID.randomUUID().toString().replace("-", "");
        mainJdbc.execute("CREATE DATABASE " + database);
        try {
            String url = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/" + database;
            DriverManagerDataSource dataSource = new DriverManagerDataSource(url, postgres.getUsername(), postgres.getPassword());
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

            // The seed records a platform admin as the creator of the societies.
            UUID platformAdmin = UUID.randomUUID();
            jdbc.update("INSERT INTO users (id, country_code, mobile, name, status, created_at, updated_at) "
                    + "VALUES (?, '+91', '9000000001', 'Platform Admin', 'ACTIVE', now(), now())", platformAdmin);
            jdbc.update("INSERT INTO user_roles (user_id, role_code, granted_at) VALUES (?, 'SUPER_ADMIN', now())", platformAdmin);

            String seed = Files.readString(SEED);
            // Demo data: the first two of the five societies (SUNRISE, LAKEVIEW) keep the run short.
            seed = replace(seed, "FOR s IN 1..5 LOOP", "FOR s IN 1..2 LOOP");
            // A real society with the same modules filled in, its own code, name, phone numbers and random values.
            String real = replace(seed, "ARRAY['SUNRISE', 'LAKEVIEW', 'PALMGROVE', 'SKYLINE', 'RIVERSIDE']", "ARRAY['REALTEST']");
            real = replace(real, "ARRAY['Sunrise Heights', 'Lakeview Residency', 'Palm Grove Enclave', 'Skyline Towers', "
                    + "'Riverside Gardens']", "ARRAY['Real Test Residency']");
            real = replace(real, "FOR s IN 1..2 LOOP", "FOR s IN 1..1 LOOP");
            real = replace(real, "'98760' || s", "'98769' || s");
            real = replace(real, "'7' || s ||", "'6' || s ||");
            real = replace(real, "SELECT setseed(0.20261206);", "SELECT setseed(0.77);");
            assertSucceeded(psql(database, copy(seed, "seed_demo.sql"), "-v", "ON_ERROR_STOP=1"));
            assertSucceeded(psql(database, copy(real, "seed_real.sql"), "-v", "ON_ERROR_STOP=1"));
            String purge = copy(Files.readString(PURGE), "purge_demo_data.sql");

            // A SUNRISE resident also lives in the real society; a LAKEVIEW resident only in the demo.
            UUID shared = userId(jdbc, "7100000001");
            UUID demoOnly = userId(jdbc, "7200000001");
            jdbc.update("INSERT INTO society_memberships (id, society_id, user_id, role_code, status, created_at, updated_at, version) "
                    + "SELECT gen_random_uuid(), id, ?, 'RESIDENT', 'ACTIVE', now(), now(), 0 FROM societies WHERE code = 'REALTEST'",
                    shared);

            String everything = checksum(jdbc, null);
            String realSociety = checksum(jdbc, "REALTEST");

            ExecResult dryRun = psql(database, purge);
            assertSucceeded(dryRun);
            assertThat(dryRun.getStderr()).contains("Society GREENWOOD not found: skipped.", "Purging society SUNRISE",
                    "Purging society LAKEVIEW", "1 account(s): society_memberships.user_id",
                    "-v execute=true -v confirm=LAKEVIEW,SUNRISE");
            assertThat(dryRun.getStdout()).contains("Rolled back: nothing was changed.");
            assertThat(checksum(jdbc, null)).as("a dry run changes nothing").isEqualTo(everything);

            ExecResult unconfirmed = psql(database, purge, "-v", "execute=true");
            assertThat(unconfirmed.getExitCode()).isNotZero();
            assertThat(unconfirmed.getStderr()).contains("To delete, also pass -v confirm=LAKEVIEW,SUNRISE");
            ExecResult wrongCodes = psql(database, purge, "-v", "execute=true", "-v", "confirm=SUNRISE");
            assertThat(wrongCodes.getExitCode()).isNotZero();

            // A society that uses a demo code under another name may be real: refused even when confirmed.
            jdbc.update("UPDATE societies SET name = 'Sunrise Heights Phase 2' WHERE code = 'SUNRISE'");
            ExecResult renamed = psql(database, purge, "-v", "execute=true", "-v", "confirm=LAKEVIEW,SUNRISE");
            assertThat(renamed.getExitCode()).isNotZero();
            assertThat(renamed.getStderr()).contains("It may be a real society");
            jdbc.update("UPDATE societies SET name = 'Sunrise Heights' WHERE code = 'SUNRISE'");
            assertThat(checksum(jdbc, null)).as("refused runs change nothing").isEqualTo(everything);

            ExecResult confirmed = psql(database, purge, "-v", "execute=true", "-v", "confirm=LAKEVIEW,SUNRISE");
            assertSucceeded(confirmed);
            assertThat(confirmed.getStdout()).contains("COMMITTED");
            assertThat(jdbc.queryForList("SELECT code FROM societies", String.class)).containsExactly("REALTEST");
            assertThat(checksum(jdbc, "REALTEST")).as("the real society is untouched").isEqualTo(realSociety);
            assertThat(count(jdbc, "SELECT count(*) FROM users WHERE id = ?", shared)).isOne();
            assertThat(count(jdbc, "SELECT count(*) FROM society_memberships WHERE user_id = ?", shared)).isOne();
            assertThat(count(jdbc, "SELECT count(*) FROM users WHERE id = ?", demoOnly)).isZero();
            assertThat(count(jdbc, "SELECT count(*) FROM users WHERE mobile IN ('9876010100', '9876020100')")).isZero();
            assertThat(count(jdbc, "SELECT count(*) FROM users WHERE mobile IN ('9876910100', '6100000001', '9000000001')"))
                    .isEqualTo(3);

            ExecResult again = psql(database, purge, "-v", "execute=true", "-v", "confirm=LAKEVIEW,SUNRISE");
            assertSucceeded(again);
            assertThat(again.getStderr()).contains("No demo society found. Nothing to do.");
        } finally {
            mainJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private static String replace(String text, String target, String replacement) {
        assertThat(text).as("the seed script still contains: %s", target).contains(target);
        return text.replace(target, replacement);
    }

    private String copy(String content, String name) throws Exception {
        Path file = Files.createTempFile("purge-it-", ".sql");
        try {
            Files.writeString(file, content);
            postgres.copyFileToContainer(MountableFile.forHostPath(file), "/tmp/" + name);
        } finally {
            Files.deleteIfExists(file);
        }
        return "/tmp/" + name;
    }

    private ExecResult psql(String database, String file, String... variables) throws Exception {
        List<String> command = new ArrayList<>(List.of("psql", "-U", postgres.getUsername(), "-d", database, "-q"));
        command.addAll(List.of(variables));
        command.addAll(List.of("-f", file));
        return postgres.execInContainer(command.toArray(String[]::new));
    }

    private static void assertSucceeded(ExecResult result) {
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
    }

    private static UUID userId(JdbcTemplate jdbc, String mobile) {
        return jdbc.queryForObject("SELECT id FROM users WHERE mobile = ?", UUID.class, mobile);
    }

    private static long count(JdbcTemplate jdbc, String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    /**
     * Row count and checksum of every row of every table, or only of one society (its rows in tables with a
     * society_id, and the accounts that are its members).
     */
    private static String checksum(JdbcTemplate jdbc, String societyCode) {
        List<String> tables = jdbc.queryForList("""
                SELECT c.relname FROM pg_class c
                WHERE c.relnamespace = 'public'::regnamespace AND c.relkind = 'r'
                  AND (CAST(? AS text) IS NULL OR EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid = c.oid AND a.attname = 'society_id'))
                ORDER BY 1""", String.class, societyCode);
        String filter = societyCode == null ? "" : " WHERE x.society_id = (SELECT id FROM societies WHERE code = ?)";
        Object[] args = societyCode == null ? new Object[0] : new Object[] {societyCode};
        StringBuilder sums = new StringBuilder();
        for (String table : tables) {
            sums.append(table).append('=').append(jdbc.queryForObject("SELECT count(*) || ':' || coalesce(sum(hashtextextended(x::text, 0)), 0) "
                    + "FROM \"" + table + "\" x" + filter, String.class, args)).append(' ');
        }
        if (societyCode != null) {
            sums.append("members=").append(jdbc.queryForObject("SELECT count(*) || ':' || coalesce(sum(hashtextextended(u::text, 0)), 0) "
                    + "FROM users u WHERE u.id IN (SELECT user_id FROM society_memberships m JOIN societies s ON s.id = m.society_id "
                    + "WHERE s.code = ?)", String.class, societyCode));
        }
        return sums.toString();
    }
}
