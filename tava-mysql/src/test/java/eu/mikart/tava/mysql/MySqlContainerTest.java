package eu.mikart.tava.mysql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import eu.mikart.tava.Tava;
import eu.mikart.tava.data.EntityRecord;
import eu.mikart.tava.query.Mutation;
import eu.mikart.tava.query.Predicate;
import eu.mikart.tava.query.Query;
import eu.mikart.tava.query.Sort;
import eu.mikart.tava.schema.Schema;
import eu.mikart.tava.schema.annotation.Entity;
import eu.mikart.tava.schema.annotation.Field;
import eu.mikart.tava.schema.annotation.Identity;
import eu.mikart.tava.schema.annotation.Index;
import eu.mikart.tava.schema.plan.ApplyOptions;
import eu.mikart.tava.schema.plan.ChangeRisk;
import eu.mikart.tava.schema.plan.SchemaPlan;
import eu.mikart.tava.testkit.AdapterContractTest;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mysql.MySQLContainer;

@Testcontainers(disabledWithoutDocker = true)
class MySqlContainerTest extends AdapterContractTest {
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:9.2");

    @Container
    static final MariaDBContainer MARIADB = new MariaDBContainer("mariadb:11.8");

    @Override
    protected Tava openTava(String namespace) {
        return Tava.open(MySql.connect(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
    }

    @Test
    void mysqlRunsSchemaAndCrudContract() {
        try (Tava tava = Tava.open(MySql.connect(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()))) {
            assertContract(tava);
        }
    }

    @Test
    void mariadbRunsSchemaAndCrudContract() {
        try (Tava tava = Tava.open(MySql.mariaDb(MARIADB.getJdbcUrl(), MARIADB.getUsername(), MARIADB.getPassword()))) {
            assertContract(tava);
        }
    }

    private static void assertContract(Tava tava) {
        tava.plan(Schema.builder()
                        .entity("accounts", entity -> {
                            entity.string("id").identity().length(36);
                            entity.string("email").required().unique().length(255);
                            entity.integer("score").required();
                            entity.string("note").length(255);
                        })
                        .build())
                .apply();

        tava.records("accounts")
                .insert(EntityRecord.builder()
                        .set("id", "a")
                        .set("email", "ada@example.com")
                        .set("score", 7)
                        .set("note", null)
                        .build());
        tava.records("accounts")
                .insert(EntityRecord.builder()
                        .set("id", "g")
                        .set("email", "grace@example.com")
                        .set("score", 9)
                        .set("note", "compiler")
                        .build());

        assertEquals(
                1,
                tava.records("accounts")
                        .find(Query.builder().where(Predicate.eq("note", null)).build())
                        .items()
                        .size());
        assertEquals(
                1,
                tava.records("accounts")
                        .update(
                                Predicate.eq("id", "a"),
                                Mutation.builder().set("score", 8).build()));
        assertEquals(
                1,
                tava.records("accounts")
                        .find(Query.builder().where(Predicate.gte("score", 9)).build())
                        .items()
                        .size());
        assertEquals(1, tava.records("accounts").delete(Predicate.contains("email", "grace")));
    }

    @Entity("punishments")
    @Index(
            name = "idx_punishments_lookup",
            fields = {"player_name", "type", "date_removed", "date_start"},
            expressions = {"LOWER(player_name)", "", "", ""})
    record Punishment(
            @Identity Long id,
            @Field(value = "player_name", length = 255) String playerName,
            @Field(value = "type", length = 255) String type,
            @Field("date_removed") Long dateRemoved,
            @Field("date_start") Long dateStart) {}

    @Entity("punishments")
    @Index(
            name = "idx_punishments_lookup",
            fields = {"player_name", "type", "date_removed", "date_start"},
            expressions = {"LOWER(player_name)", "", "", ""},
            directions = {Sort.Direction.ASC, Sort.Direction.ASC, Sort.Direction.DESC, Sort.Direction.ASC})
    record PunishmentDesc(
            @Identity Long id,
            @Field(value = "player_name", length = 255) String playerName,
            @Field(value = "type", length = 255) String type,
            @Field("date_removed") Long dateRemoved,
            @Field("date_start") Long dateStart) {}

    @Test
    void mysqlRecognizesExistingCreatesAndReportsExpressionIndexMismatches() {
        try (Tava tava = Tava.open(MySql.connect(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()))) {
            exec(tava, "DROP TABLE IF EXISTS `punishments`");
            exec(
                    tava,
                    "CREATE TABLE `punishments` ("
                            + "`id` BIGINT NOT NULL PRIMARY KEY, "
                            + "`player_name` VARCHAR(255), "
                            + "`type` VARCHAR(255), "
                            + "`date_removed` BIGINT, "
                            + "`date_start` BIGINT)");
            exec(
                    tava,
                    "CREATE INDEX `idx_punishments_lookup` ON `punishments` "
                            + "((LOWER(`player_name`)), `type`, `date_removed`, `date_start`)");

            Schema schema = Schema.of(Punishment.class);
            SchemaPlan existingPlan = tava.plan(schema);
            assertTrue(
                    existingPlan.changes().isEmpty(),
                    () -> "Expected no changes for existing MySQL expression index, got: " + existingPlan.changes());

            // Direction mismatch must be reported explicitly as DESTRUCTIVE (opt-in rebuild).
            SchemaPlan dirMismatch = tava.plan(Schema.of(PunishmentDesc.class));
            assertEquals(1, dirMismatch.changes().size());
            String desc = dirMismatch.changes().getFirst().description();
            assertEquals(
                    ChangeRisk.DESTRUCTIVE, dirMismatch.changes().getFirst().risk());
            assertTrue(desc.contains("Replace index idx_punishments_lookup"), desc);
            assertTrue(desc.contains("position 3 direction"), desc);
            dirMismatch.apply(ApplyOptions.allowing(ChangeRisk.DESTRUCTIVE));
            assertTrue(tava.plan(Schema.of(PunishmentDesc.class)).changes().isEmpty());

            // Drop and recreate via normal schema plan, then repeated plan must be empty.
            exec(tava, "DROP INDEX `idx_punishments_lookup` ON `punishments`");
            SchemaPlan createPlan = tava.plan(schema);
            assertTrue(createPlan.changes().stream()
                    .anyMatch(c -> c.description().contains("Create index idx_punishments_lookup")));
            createPlan.apply();
            assertTrue(tava.plan(schema).changes().isEmpty());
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
