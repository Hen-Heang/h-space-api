package com.henheang.financeapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.henheang.hubapi.HubApiApplication;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * Finance V3 ({@code V3__finance_owner_app_users.sql}) run the way production would meet it: in a
 * throwaway schema of the test database, migrate security-api's and hub's sets fully and finance's
 * only to V2, write synthetic legacy-owned Finance rows, then apply V3. Every check is made with
 * {@code scripts/finance-owner-migration/verify-owners.sql}, the same read-only script a person
 * runs before and after, so the script is tested too.
 *
 * <p>The schema is dropped after each test. It never touches {@code hub_api_test}'s data.
 */
@SpringBootTest(classes = HubApiApplication.class)
class FinanceOwnerMigrationIntegrationTest {

    private static final Path VERIFY_SCRIPT =
            Path.of("..", "scripts", "finance-owner-migration", "verify-owners.sql");
    private static final List<String> USER_FKEYS =
            List.of(
                    "finance_categories_user_id_fkey",
                    "finance_payment_methods_user_id_fkey",
                    "finance_recurring_transactions_user_id_fkey",
                    "finance_transactions_user_id_fkey");

    @Autowired private DataSourceProperties dataSourceProperties;

    private String schema;
    private Connection connection;
    private SingleConnectionDataSource dataSource;
    private JdbcTemplate jdbc;

    // Synthetic owners. carol already has an app_users row (an Inbox user);
    // dave has a users row but no Finance data, so V3 must not anchor him.
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final UUID carol = UUID.randomUUID();
    private final UUID dave = UUID.randomUUID();

    @BeforeEach
    void scratchSchemaAtFinanceV2() throws SQLException {
        schema = "finance_v3_mig_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        connection =
                DriverManager.getConnection(
                        dataSourceProperties.determineUrl(),
                        dataSourceProperties.determineUsername(),
                        dataSourceProperties.determinePassword());
        dataSource = new SingleConnectionDataSource(connection, true);
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE SCHEMA " + schema);

        migrate("classpath:db/migration", "flyway_schema_history", null);
        migrate("classpath:db/hub-migration", "flyway_hub_schema_history", null);
        migrate("classpath:db/finance-migration", "flyway_finance_schema_history", "2");
    }

    @AfterEach
    void dropScratchSchema() throws SQLException {
        try {
            jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        } finally {
            connection.close();
        }
    }

    // ---- A / D: legacy owners keep everything ----------------------------------------

    @Test
    void v3KeepsEveryRowAndOwner_andAnchorsExactlyTheFinanceOwners() throws IOException {
        seedLegacyFinance();
        jdbc.update("INSERT INTO app_users (id) VALUES (?)", carol);
        Object carolCreated =
                jdbc.queryForObject(
                        "SELECT created_at FROM app_users WHERE id = ?", Object.class, carol);
        List<List<Map<String, Object>>> before = verify();
        Map<String, Object> ownersBefore = before.get(1).get(0);
        assertThat(ownersBefore.get("finance_owners")).isEqualTo(3L);
        assertThat(ownersBefore.get("finance_owners_missing_from_app_users")).isEqualTo(2L);
        List<String> indexesBefore = indexDefinitions();

        migrateFinanceToLatest();

        List<List<Map<String, Object>>> after = verify();
        // 1. same rows, counts, owner counts and (id, owner) checksums per table
        assertThat(after.get(0)).isEqualTo(before.get(0));
        assertThat(after.get(0))
                .extracting(r -> r.get("table_name") + "=" + r.get("row_count"))
                .containsExactly(
                        "finance_categories=3",
                        "finance_payment_methods=2",
                        "finance_recurring_transactions=1",
                        "finance_transactions=4");
        // 3. same per-owner counts
        assertThat(after.get(2)).isEqualTo(before.get(2));
        // 2. every owner anchored, still in users too
        Map<String, Object> ownersAfter = after.get(1).get(0);
        assertThat(ownersAfter.get("finance_owners")).isEqualTo(3L);
        assertThat(ownersAfter.get("in_users")).isEqualTo(3L);
        assertThat(ownersAfter.get("in_app_users")).isEqualTo(3L);
        assertThat(ownersAfter.get("finance_owners_missing_from_app_users")).isEqualTo(0L);
        // backfill: exactly the finance owners; carol's existing row untouched
        assertThat(jdbc.queryForList("SELECT id FROM app_users", UUID.class))
                .containsExactlyInAnyOrder(alice, bob, carol);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT created_at FROM app_users WHERE id = ?",
                                Object.class,
                                carol))
                .isEqualTo(carolCreated);

        // 4. the four owner keys reference app_users, ON DELETE CASCADE; every
        //    other foreign key (the composites) is exactly as before
        Map<String, Map<String, Object>> fksBefore = byConstraint(before.get(3));
        Map<String, Map<String, Object>> fksAfter = byConstraint(after.get(3));
        assertThat(fksAfter.keySet()).isEqualTo(fksBefore.keySet());
        for (String fk : USER_FKEYS) {
            assertThat(fksBefore.get(fk).get("references_table")).isEqualTo("users");
            assertThat(fksAfter.get(fk).get("references_table")).isEqualTo("app_users");
            assertThat(fksAfter.get(fk).get("definition"))
                    .isEqualTo("FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE");
        }
        assertThat(fksAfter.keySet())
                .contains(
                        "fk_finance_recurring_category",
                        "fk_finance_recurring_payment_method",
                        "fk_finance_transactions_category",
                        "fk_finance_transactions_payment_method",
                        "fk_finance_transactions_recurring");
        fksBefore.keySet().stream()
                .filter(fk -> !USER_FKEYS.contains(fk))
                .forEach(fk -> assertThat(fksAfter.get(fk)).isEqualTo(fksBefore.get(fk)));
        // unique constraints and every index unchanged
        assertThat(indexDefinitions()).isEqualTo(indexesBefore);
        // 5. history
        assertThat(after.get(4))
                .extracting(r -> r.get("version") + ":" + r.get("success"))
                .contains("1:true", "2:true", "3:true");
    }

    @Test
    void afterV3_aUsersDeleteNoLongerCascades_butAnAppUsersDeleteRemovesAllFourTables() {
        seedLegacyFinance();
        migrateFinanceToLatest();

        // Legacy account hard-deleted: Bob's Finance stays, owned by the same UUID.
        jdbc.update("DELETE FROM users WHERE id = ?", bob);
        assertThat(ownedRows(bob)).isEqualTo(2);

        // Removing Alice's anchor cascades through all four tables in one
        // statement, composite keys included.
        jdbc.update("DELETE FROM app_users WHERE id = ?", alice);
        assertThat(ownedRows(alice)).isZero();
        assertThat(ownedRows(bob)).isEqualTo(2);
    }

    @Test
    void afterV3_aFinanceRowNeedsAnAppUsersOwner_notAUsersRow() {
        migrateFinanceToLatest();
        UUID supabaseOnly = UUID.randomUUID();

        assertThatThrownBy(() -> insertCategory(UUID.randomUUID(), supabaseOnly, "No anchor"))
                .hasMessageContaining("finance_categories_user_id_fkey");

        jdbc.update("INSERT INTO app_users (id) VALUES (?)", supabaseOnly);
        insertCategory(UUID.randomUUID(), supabaseOnly, "Anchored");
        assertThat(ownedRows(supabaseOnly)).isEqualTo(1);
    }

    // ---- fail safe: stop, change nothing ----------------------------------------------

    @Test
    void anOwnerMissingFromUsers_stopsV3_andRollsBackEverything() throws IOException {
        seedLegacyFinance();
        // Drift: someone removed a key and left a row whose owner is no account.
        jdbc.execute(
                "ALTER TABLE finance_transactions DROP CONSTRAINT finance_transactions_user_id_fkey");
        insertTransaction(UUID.randomUUID(), UUID.randomUUID(), null, null, null);
        List<List<Map<String, Object>>> before = verify();

        assertThatThrownBy(this::migrateFinanceToLatest)
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining(
                        "finance_transactions has 1 row(s) whose user_id is not in users");

        assertUnchangedSince(before);
    }

    @Test
    void anUnexpectedOwnerKey_stopsV3_andRollsBackEverything() throws IOException {
        seedLegacyFinance();
        jdbc.execute(
                "ALTER TABLE finance_payment_methods RENAME CONSTRAINT"
                        + " finance_payment_methods_user_id_fkey TO renamed_by_hand");
        List<List<Map<String, Object>>> before = verify();

        assertThatThrownBy(this::migrateFinanceToLatest)
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining(
                        "expected finance_payment_methods_user_id_fkey referencing users, found none");

        assertUnchangedSince(before);
    }

    // The checks above stop V3 before it writes. This one lets it get as far as
    // possible - lock, checks, backfill, three of the four keys re-pointed - and
    // then fails it at the last table, proving the whole file is one transaction.
    // An event trigger (database-wide, so it matches only this test's schema and
    // is always dropped) raises on ALTER TABLE of finance_transactions.
    @Test
    void aFailureAtTheLastTable_rollsBackTheBackfillAndTheKeysAlreadyRepointed()
            throws IOException {
        seedLegacyFinance();
        List<List<Map<String, Object>>> before = verify();
        String trigger = schema + "_fail_last";
        jdbc.execute(
                "CREATE FUNCTION "
                        + trigger
                        + "() RETURNS event_trigger LANGUAGE plpgsql AS $$ BEGIN"
                        + " IF EXISTS (SELECT 1 FROM pg_event_trigger_ddl_commands()"
                        + " WHERE object_identity = '"
                        + schema
                        + ".finance_transactions') THEN"
                        + " RAISE EXCEPTION 'synthetic failure at finance_transactions';"
                        + " END IF; END $$");
        try {
            jdbc.execute(
                    "CREATE EVENT TRIGGER "
                            + trigger
                            + " ON ddl_command_end WHEN TAG IN ('ALTER TABLE')"
                            + " EXECUTE FUNCTION "
                            + trigger
                            + "()");

            assertThatThrownBy(this::migrateFinanceToLatest)
                    .isInstanceOf(FlywayException.class)
                    .hasMessageContaining("synthetic failure at finance_transactions");
        } finally {
            jdbc.execute("DROP EVENT TRIGGER IF EXISTS " + trigger);
            jdbc.execute("DROP FUNCTION IF EXISTS " + trigger + "()");
        }

        // The backfill ran and three keys had moved; all of it is undone.
        assertUnchangedSince(before);
        Map<String, Map<String, Object>> fks = byConstraint(verify().get(3));
        USER_FKEYS.forEach(
                fk -> assertThat(fks.get(fk).get("references_table")).isEqualTo("users"));
    }

    private void assertUnchangedSince(List<List<Map<String, Object>>> before) throws IOException {
        // Rows, owners, keys and history exactly as before, and no app_users row:
        // nothing V3 did before the error survived.
        assertThat(verify()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_users", Long.class)).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM flyway_finance_schema_history"
                                        + " WHERE version = '3' AND success",
                                Long.class))
                .isZero();
    }

    // ---- data ----------------------------------------------------------------------------

    private void seedLegacyFinance() {
        for (UUID id : List.of(alice, bob, carol, dave)) {
            jdbc.update(
                    "INSERT INTO users (id, email, email_verified, created_at, updated_at)"
                            + " VALUES (?, ?, TRUE, now(), now())",
                    id,
                    "v3-" + id + "@example.com");
        }
        // Alice: a full set, with every composite key in use.
        UUID food = UUID.randomUUID();
        UUID salary = UUID.randomUUID();
        UUID card = UUID.randomUUID();
        UUID rule = UUID.randomUUID();
        insertCategory(food, alice, "Test Food");
        insertCategory(salary, alice, "Test Salary");
        jdbc.update(
                "INSERT INTO finance_payment_methods (id, user_id, name) VALUES (?, ?, ?)",
                card,
                alice,
                "Test Card");
        jdbc.update(
                "INSERT INTO finance_recurring_transactions (id, user_id, type, description,"
                        + " amount_krw, category_id, payment_method_id, frequency, next_date,"
                        + " anchor_day) VALUES (?, ?, 'expense', 'Test rent', 500000, ?, ?,"
                        + " 'monthly', DATE '2026-12-01', 1)",
                rule,
                alice,
                food,
                card);
        insertTransaction(UUID.randomUUID(), alice, food, card, rule);
        insertTransaction(UUID.randomUUID(), alice, food, null, null);
        insertTransaction(UUID.randomUUID(), alice, null, null, null);
        // Bob: one category, one transaction. Carol: a payment method only.
        UUID bobs = UUID.randomUUID();
        insertCategory(bobs, bob, "Test Food");
        insertTransaction(UUID.randomUUID(), bob, bobs, null, null);
        jdbc.update(
                "INSERT INTO finance_payment_methods (id, user_id, name) VALUES (?, ?, ?)",
                UUID.randomUUID(),
                carol,
                "Test Cash");
    }

    private void insertCategory(UUID id, UUID userId, String name) {
        jdbc.update(
                "INSERT INTO finance_categories (id, user_id, name) VALUES (?, ?, ?)",
                id,
                userId,
                name);
    }

    private void insertTransaction(
            UUID id, UUID userId, UUID categoryId, UUID paymentMethodId, UUID recurringId) {
        jdbc.update(
                "INSERT INTO finance_transactions (id, user_id, date, type, description,"
                        + " amount_krw, category_id, payment_method_id, recurring_id)"
                        + " VALUES (?, ?, DATE '2026-11-03', 'expense', 'Synthetic', 1000, ?, ?, ?)",
                id,
                userId,
                categoryId,
                paymentMethodId,
                recurringId);
    }

    private int ownedRows(UUID userId) {
        Integer n =
                jdbc.queryForObject(
                        "SELECT (SELECT count(*) FROM finance_categories WHERE user_id = ?)"
                                + " + (SELECT count(*) FROM finance_payment_methods WHERE user_id = ?)"
                                + " + (SELECT count(*) FROM finance_recurring_transactions"
                                + " WHERE user_id = ?)"
                                + " + (SELECT count(*) FROM finance_transactions WHERE user_id = ?)",
                        Integer.class,
                        userId,
                        userId,
                        userId,
                        userId);
        return n == null ? 0 : n;
    }

    // ---- schema helpers -----------------------------------------------------------------

    private void migrateFinanceToLatest() {
        migrate("classpath:db/finance-migration", "flyway_finance_schema_history", null);
    }

    // The same settings HubFlywayConfig uses, pointed at the scratch schema.
    private void migrate(String location, String historyTable, String target) {
        var config =
                Flyway.configure()
                        .dataSource(dataSource)
                        .schemas(schema)
                        .defaultSchema(schema)
                        .createSchemas(false)
                        .locations(location)
                        .table(historyTable)
                        .baselineOnMigrate(true)
                        .baselineVersion("0");
        if (target != null) {
            config.target(target);
        }
        try {
            config.load().migrate();
        } finally {
            jdbc.execute("SET search_path TO " + schema);
        }
    }

    private List<String> indexDefinitions() {
        return jdbc.queryForList(
                "SELECT indexdef FROM pg_indexes WHERE schemaname = ? AND tablename LIKE 'finance_%'"
                        + " ORDER BY indexname",
                String.class, schema);
    }

    private static Map<String, Map<String, Object>> byConstraint(List<Map<String, Object>> rows) {
        return rows.stream()
                .collect(Collectors.toMap(r -> (String) r.get("constraint_name"), r -> r));
    }

    // Runs verify-owners.sql as written, statement by statement, skipping its
    // BEGIN / ROLLBACK (each query here is a plain read), and returns the five
    // result sets in order.
    private List<List<Map<String, Object>>> verify() throws IOException {
        String withoutComments =
                Files.readAllLines(VERIFY_SCRIPT, StandardCharsets.UTF_8).stream()
                        .filter(line -> !line.stripLeading().startsWith("--"))
                        .collect(Collectors.joining("\n"));
        List<List<Map<String, Object>>> results =
                Arrays.stream(withoutComments.split(";"))
                        .map(String::strip)
                        .filter(sql -> !sql.isEmpty())
                        .filter(sql -> !sql.startsWith("BEGIN") && !sql.startsWith("ROLLBACK"))
                        .map(jdbc::queryForList)
                        .toList();
        assertThat(results).hasSize(5);
        return results;
    }
}
