package eu.mikart.tava.h2;

import static org.junit.jupiter.api.Assertions.*;

import eu.mikart.tava.Tava;
import eu.mikart.tava.data.EntityRecord;
import eu.mikart.tava.data.Identity;
import eu.mikart.tava.data.MutationResult;
import eu.mikart.tava.jdbc.StatementCache;
import eu.mikart.tava.query.Aggregation;
import eu.mikart.tava.query.Mutation;
import eu.mikart.tava.query.Predicate;
import eu.mikart.tava.query.Query;
import eu.mikart.tava.query.Sort;
import eu.mikart.tava.schema.ReferentialAction;
import eu.mikart.tava.schema.Schema;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class H2FeaturesTest {
    @Test
    void cachedStatementsDiscardAbandonedBatchEntries() throws SQLException {
        String insert = "INSERT INTO items (id) VALUES (?)";
        try (var connection = StatementCache.wrap(DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID()), 1);
                var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE items (id INTEGER PRIMARY KEY)");
            try (var statement = connection.prepareStatement(insert)) {
                statement.setInt(1, 1);
                statement.addBatch();
            }
            try (var statement = connection.prepareStatement(insert)) {
                statement.setInt(1, 2);
                statement.addBatch();
                assertArrayEquals(new int[] {1}, statement.executeBatch());
            }
            try (var rows = sql.executeQuery("SELECT id FROM items")) {
                assertTrue(rows.next());
                assertEquals(2, rows.getInt(1));
                assertFalse(rows.next());
            }
        }
    }

    @Test
    void supportsH2FallbackBatchUpsertAggregationOffsetAndConstraints() {
        Schema schema = Schema.builder()
                .entity("accounts", entity -> {
                    entity.string("id").identity().length(36);
                    entity.string("name").notNull().length(100);
                    entity.integer("score").notNull().check("\"score\" >= 0");
                })
                .entity("orders", entity -> {
                    entity.string("id").identity().length(36);
                    entity.string("accountId")
                            .notNull()
                            .length(36)
                            .references("accounts", "id", ReferentialAction.CASCADE, ReferentialAction.NO_ACTION);
                    entity.integer("amount").notNull();
                })
                .build();
        try (Tava tava = Tava.open(H2.memory("features-" + UUID.randomUUID()))) {
            tava.plan(schema).apply();
            var accounts = tava.records("accounts");
            List<MutationResult> inserted = accounts.insertIfAbsent(List.of(
                    EntityRecord.builder()
                            .set("id", "a1")
                            .set("name", "Ada")
                            .set("score", 10)
                            .build(),
                    EntityRecord.builder()
                            .set("id", "a2")
                            .set("name", "Grace")
                            .set("score", 20)
                            .build(),
                    EntityRecord.builder()
                            .set("id", "a1")
                            .set("name", "Dup")
                            .set("score", 99)
                            .build()));
            assertTrue(inserted.get(0).inserted());
            assertTrue(inserted.get(1).inserted());
            assertTrue(inserted.get(2).conflicted());

            List<MutationResult> upserted = accounts.upsert(
                    List.of(Identity.of("id", "a1"), Identity.of("id", "a3")),
                    List.of(
                            EntityRecord.builder()
                                    .set("id", "a1")
                                    .set("name", "Ada")
                                    .set("score", 15)
                                    .build(),
                            EntityRecord.builder()
                                    .set("id", "a3")
                                    .set("name", "Linus")
                                    .set("score", 30)
                                    .build()),
                    List.of(
                            Mutation.builder().set("score", 15).build(),
                            Mutation.builder().set("score", 30).build()));
            assertTrue(upserted.get(0).updated());
            assertTrue(upserted.get(1).inserted());

            accounts.updateById(
                    Identity.of("id", "a1"), Mutation.builder().max("score", 50).build());
            assertEquals(
                    50,
                    ((Number) accounts.findById(Identity.of("id", "a1"))
                                    .orElseThrow()
                                    .get("score"))
                            .intValue());

            assertEquals(1L, accounts.count(Predicate.eqIgnoreCase("name", "ada")));
            assertEquals(1L, accounts.count(Predicate.startsWithIgnoreCase("name", "gra")));
            assertEquals(2L, accounts.count(Predicate.not(Predicate.eq("id", "a1"))));

            var page = accounts.find(
                    Query.builder().sort(Sort.desc("score")).limit(1).offset(1).build());
            assertEquals(
                    List.of("a3"), page.items().stream().map(r -> r.get("id")).toList());
            assertEquals(
                    "a3",
                    accounts.findOne(Query.builder()
                                    .sort(Sort.desc("score"))
                                    .offset(1)
                                    .build())
                            .orElseThrow()
                            .get("id"));

            var agg = accounts.aggregate(new Aggregation(
                    Predicate.all(),
                    List.of(),
                    List.of(
                            Aggregation.Metric.count("total"),
                            Aggregation.Metric.countWhere("high", Predicate.gte("score", 30)))));
            assertEquals(3L, ((Number) agg.getFirst().get("total")).longValue());
            assertEquals(2L, ((Number) agg.getFirst().get("high")).longValue());

            tava.records("orders")
                    .insert(EntityRecord.builder()
                            .set("id", "o1")
                            .set("accountId", "a1")
                            .set("amount", 5)
                            .build());
            assertEquals(1L, tava.executeSql("DELETE FROM \"accounts\" WHERE \"id\" = ?", List.of("a1")));
            assertEquals(0L, tava.records("orders").count(Predicate.all()));
        }
    }
}
