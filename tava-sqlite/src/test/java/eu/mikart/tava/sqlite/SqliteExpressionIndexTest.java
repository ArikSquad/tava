package eu.mikart.tava.sqlite;

import static org.junit.jupiter.api.Assertions.*;

import eu.mikart.tava.Tava;
import eu.mikart.tava.query.Sort;
import eu.mikart.tava.schema.Schema;
import eu.mikart.tava.schema.annotation.Entity;
import eu.mikart.tava.schema.annotation.Field;
import eu.mikart.tava.schema.annotation.Identity;
import eu.mikart.tava.schema.annotation.Index;
import eu.mikart.tava.schema.plan.ApplyOptions;
import eu.mikart.tava.schema.plan.ChangeRisk;
import eu.mikart.tava.schema.plan.SchemaPlan;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

class SqliteExpressionIndexTest {
    @Entity("punishments")
    @Index(
            name = "idx_punishments_lookup",
            fields = {"player_name", "type", "date_removed", "date_start"},
            expressions = {"LOWER(player_name)", "", "", ""})
    record Punishment(
            @Identity Long id,
            @Field("player_name") String playerName,
            @Field("type") String type,
            @Field("date_removed") Long dateRemoved,
            @Field("date_start") Long dateStart) {}

    @Entity("punishments")
    @Index(
            name = "idx_punishments_lookup",
            fields = {"player_name", "type", "date_removed", "date_start"},
            expressions = {"LOWER(player_name)", "", "", ""},
            directions = {Sort.Direction.ASC, Sort.Direction.ASC, Sort.Direction.DESC, Sort.Direction.ASC},
            collations = {"NOCASE", "", "", ""})
    record PunishmentWithDirAndCollation(
            @Identity Long id,
            @Field("player_name") String playerName,
            @Field("type") String type,
            @Field("date_removed") Long dateRemoved,
            @Field("date_start") Long dateStart) {}

    @Entity("punishments")
    @Index(
            name = "idx_punishments_unique_lower",
            fields = {"player_name"},
            expressions = {"LOWER(player_name)"},
            unique = true)
    record PunishmentUniqueExpr(
            @Identity Long id,
            @Field("player_name") String playerName,
            @Field("type") String type,
            @Field("date_removed") Long dateRemoved,
            @Field("date_start") Long dateStart) {}

    @Test
    void recognizesExistingExpressionIndexWithoutChanges() {
        try (Tava tava = Tava.open(Sqlite.memory("expr-existing"))) {
            exec(
                    tava,
                    "CREATE TABLE \"punishments\" ("
                            + "\"id\" INTEGER PRIMARY KEY, "
                            + "\"player_name\" TEXT, "
                            + "\"type\" TEXT, "
                            + "\"date_removed\" INTEGER, "
                            + "\"date_start\" INTEGER)");
            exec(
                    tava,
                    "CREATE INDEX \"idx_punishments_lookup\" ON \"punishments\" "
                            + "(((lower(\"player_name\"))), \"type\", \"date_removed\", \"date_start\")");

            SchemaPlan plan = tava.plan(Schema.of(Punishment.class));
            assertTrue(plan.changes().isEmpty(), () -> "Expected no changes, got: " + plan.changes());
        }
    }

    @Test
    void createsMissingExpressionIndexAndRepeatedPlanIsEmpty() {
        try (Tava tava = Tava.open(Sqlite.memory("expr-create"))) {
            Schema schema = Schema.of(Punishment.class);
            SchemaPlan first = tava.plan(schema);
            assertTrue(first.changes().stream().anyMatch(c -> c.description().contains("Create index")));
            first.apply();

            SchemaPlan second = tava.plan(schema);
            assertTrue(second.changes().isEmpty(), () -> "Expected no changes after apply, got: " + second.changes());
        }
    }

    @Test
    void recognizesAndValidatesDirectionAndCollation() {
        try (Tava tava = Tava.open(Sqlite.memory("expr-dir-coll"))) {
            Schema schema = Schema.of(PunishmentWithDirAndCollation.class);
            tava.plan(schema).apply();
            assertTrue(tava.plan(schema).changes().isEmpty());

            // Declared without DESC / NOCASE should report both mismatches clearly as DESTRUCTIVE (explicit opt-in).
            SchemaPlan mismatch = tava.plan(Schema.of(Punishment.class));
            assertEquals(1, mismatch.changes().size());
            String desc = mismatch.changes().getFirst().description();
            assertEquals(ChangeRisk.DESTRUCTIVE, mismatch.changes().getFirst().risk());
            assertTrue(desc.contains("Replace index idx_punishments_lookup"), desc);
            assertTrue(desc.contains("collation"), desc);
            assertTrue(desc.contains("direction"), desc);
            // Default apply() must still block index replacement.
            assertThrows(IllegalStateException.class, mismatch::apply);
            // Explicit opt-in replaces the index cleanly and repeated plan is empty.
            mismatch.apply(ApplyOptions.allowing(ChangeRisk.DESTRUCTIVE));
            assertTrue(tava.plan(Schema.of(Punishment.class)).changes().isEmpty());
        }
    }

    @Test
    void reportsExpressionOrderAndUniquenessMismatches() {
        try (Tava tava = Tava.open(Sqlite.memory("expr-mismatches"))) {
            exec(
                    tava,
                    "CREATE TABLE \"punishments\" ("
                            + "\"id\" INTEGER PRIMARY KEY, "
                            + "\"player_name\" TEXT, "
                            + "\"type\" TEXT, "
                            + "\"date_removed\" INTEGER, "
                            + "\"date_start\" INTEGER)");
            exec(
                    tava,
                    "CREATE UNIQUE INDEX \"idx_punishments_lookup\" ON \"punishments\" "
                            + "(UPPER(player_name), \"date_removed\", \"type\", \"date_start\")");

            SchemaPlan plan = tava.plan(Schema.of(Punishment.class));
            assertEquals(1, plan.changes().size());
            String desc = plan.changes().getFirst().description();
            assertEquals(ChangeRisk.DESTRUCTIVE, plan.changes().getFirst().risk());
            assertTrue(desc.contains("uniqueness"), desc);
            assertTrue(desc.contains("position 1 expression"), desc);
            assertTrue(desc.contains("position 2 column"), desc);
            assertTrue(desc.contains("position 3 column"), desc);
        }
    }

    @Test
    void reportsPartialFilterAsUnverified() {
        try (Tava tava = Tava.open(Sqlite.memory("expr-partial"))) {
            exec(
                    tava,
                    "CREATE TABLE \"punishments\" ("
                            + "\"id\" INTEGER PRIMARY KEY, "
                            + "\"player_name\" TEXT, "
                            + "\"type\" TEXT, "
                            + "\"date_removed\" INTEGER, "
                            + "\"date_start\" INTEGER)");
            exec(
                    tava,
                    "CREATE INDEX \"idx_punishments_lookup\" ON \"punishments\" "
                            + "(LOWER(player_name), \"type\", \"date_removed\", \"date_start\") "
                            + "WHERE \"date_removed\" IS NULL");

            SchemaPlan plan = tava.plan(Schema.of(Punishment.class));
            assertEquals(1, plan.changes().size());
            String desc = plan.changes().getFirst().description();
            assertEquals(ChangeRisk.UNSUPPORTED, plan.changes().getFirst().risk());
            assertTrue(desc.contains("Cannot verify index idx_punishments_lookup"), desc);
            assertTrue(desc.contains("partial filter"), desc);
        }
    }

    @Test
    void uniqueExpressionIndexDoesNotMarkUnderlyingColumnUnique() {
        try (Tava tava = Tava.open(Sqlite.memory("expr-unique-col"))) {
            Schema schema = Schema.of(PunishmentUniqueExpr.class);
            tava.plan(schema).apply();
            assertTrue(tava.plan(schema).changes().isEmpty());

            var inspected = tava.schema().inspect().entities().getFirst();
            var playerField = inspected.fields().stream()
                    .filter(f -> f.name().equals("player_name"))
                    .findFirst()
                    .orElseThrow();
            assertFalse(playerField.unique());
        }
    }

    @Test
    void addsNotNullFieldWithDefaultAndReconcilesExactSchemaWithOptIn() {
        try (Tava tava = Tava.open(Sqlite.memory("schema-evolution"))) {
            Schema v1 = Schema.builder()
                    .entity("accounts", e -> {
                        e.string("id").identity();
                        e.string("name");
                        e.string("legacy");
                    })
                    .entity("obsolete", e -> e.string("id").identity())
                    .build();
            tava.plan(v1).apply();

            Schema v2 = Schema.builder()
                    .entity("accounts", e -> {
                        e.string("id").identity();
                        e.string("name");
                        e.integer("score").notNull().defaultValue("0");
                    })
                    .build();
            SchemaPlan addPlan = tava.plan(v2);
            assertEquals(1, addPlan.changes().size());
            assertEquals(ChangeRisk.SAFE, addPlan.changes().getFirst().risk());
            addPlan.apply();

            SchemaPlan exactPlan = tava.schema().planExact(v2);
            assertEquals(2, exactPlan.changes().size());
            assertTrue(exactPlan.changes().stream().allMatch(c -> c.risk() == ChangeRisk.DESTRUCTIVE));
            assertThrows(IllegalStateException.class, exactPlan::apply);
            exactPlan.apply(ApplyOptions.allowing(ChangeRisk.DESTRUCTIVE));
            assertTrue(tava.schema().planExact(v2).changes().isEmpty());
        }
    }

    private static void exec(Tava tava, String sql) {
        tava.nativeAccess().withNative(Connection.class, conn -> {
            try (Statement statement = conn.createStatement()) {
                statement.execute(sql);
                return null;
            } catch (SQLException failure) {
                throw new RuntimeException(failure);
            }
        });
    }
}
