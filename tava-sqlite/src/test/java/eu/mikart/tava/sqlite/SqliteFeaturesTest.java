package eu.mikart.tava.sqlite;

import static org.junit.jupiter.api.Assertions.*;

import eu.mikart.tava.Tava;
import eu.mikart.tava.TavaException;
import eu.mikart.tava.data.EntityRecord;
import eu.mikart.tava.data.Identity;
import eu.mikart.tava.data.MutationResult;
import eu.mikart.tava.jdbc.JdbcProfile;
import eu.mikart.tava.query.FieldRef;
import eu.mikart.tava.query.Mutation;
import eu.mikart.tava.query.Predicate;
import eu.mikart.tava.query.TypedAggregation;
import eu.mikart.tava.query.TypedMutation;
import eu.mikart.tava.query.TypedQuery;
import eu.mikart.tava.schema.Schema;
import eu.mikart.tava.sqlite.SqliteTestModels.Player;
import eu.mikart.tava.sqlite.SqliteTestModels.PlayerSummary;
import eu.mikart.tava.sqlite.SqliteTestModels.PrimitiveVote;
import eu.mikart.tava.sqlite.SqliteTestModels.Vote;
import eu.mikart.tava.sqlite.SqliteTestModels.VoteStats;
import eu.mikart.tava.sqlite.SqliteTestModels.VoteTotal;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteFeaturesTest {
    @Test
    void fileAdapterPoolsConnectionsAndPreservesWalAcrossOperations(@TempDir Path dir) throws Exception {
        Path db = dir.resolve("pooled.db");
        Path wal = dir.resolve("pooled.db-wal");
        try (Tava tava = Tava.open(Sqlite.file(db))) {
            tava.plan(Schema.of(Player.class)).apply();
            var players = tava.entityHandle(Player.class);
            players.insert(new Player("p1", "Alice", 10));
            assertTrue(Files.exists(wal));
            Connection first = tava.nativeAccess().withNative(Connection.class, SqliteFeaturesTest::unwrap);
            Connection second = tava.nativeAccess().withNative(Connection.class, SqliteFeaturesTest::unwrap);
            assertSame(first, second);
            assertEquals("Alice", players.findById("p1").orElseThrow().name());
        }
        Path backup = dir.resolve("backup.db");
        Sqlite.backup(db, backup);
        try (Tava restored = Tava.open(Sqlite.file(backup))) {
            assertEquals(
                    10,
                    restored.entityHandle(Player.class)
                            .findById("p1")
                            .orElseThrow()
                            .score());
        }
    }

    @Test
    void dataSourceWithOptionsAppliesPragmasOncePerPhysicalConnection(@TempDir Path dir) {
        String url = "jdbc:sqlite:" + dir.resolve("ds.db").toAbsolutePath();
        DataSource ds = new SimpleDataSource(url);
        SqliteOptions options = SqliteOptions.builder()
                .foreignKeys(true)
                .journalMode(SqliteOptions.JournalMode.WAL)
                .build();
        try (Tava tava = Tava.open(Sqlite.connect(ds, options))) {
            tava.plan(Schema.of(Player.class)).apply();
            tava.nativeAccess().withNative(Connection.class, conn -> {
                try (var st = conn.createStatement()) {
                    assertEquals(1, st.executeQuery("PRAGMA foreign_keys").getInt(1));
                } catch (SQLException failure) {
                    throw new RuntimeException(failure);
                }
                return null;
            });
        }
    }

    @Test
    void sqliteAutoincrementReturningKeyAndIdempotentSchemaPlan() {
        try (Tava tava = Tava.open(Sqlite.memory("autoinc"))) {
            Schema schema = Schema.of(Player.class, Vote.class);
            tava.plan(schema).apply();
            assertTrue(tava.plan(schema).changes().isEmpty());

            tava.entityHandle(Player.class).insert(new Player("p1", "Ada", 5));
            var votes = tava.entityHandle(Vote.class);
            Long id1 = votes.insertReturningKey(new Vote(null, "p1", "Ada", 1, 1, 1, 1), "id", Long.class);
            Long id2 = votes.insertReturningKey(new Vote(null, "p1", "Ada", 2, 2, 2, 2), "id", Long.class);
            assertEquals(1L, id1);
            assertEquals(2L, id2);

            assertTrue(tava.entityHandle(Player.class).deleteById("p1").deleted());
            assertEquals(0L, votes.count(Predicate.all()));
        }
    }

    @Test
    void batchInsertIfAbsentAndBatchUpsertWithConflictAndExpressions() {
        try (Tava tava = Tava.open(Sqlite.memory("batch-upsert"))) {
            tava.plan(Schema.of(Player.class)).apply();
            var players = tava.entityHandle(Player.class);

            List<MutationResult> initial = players.insertIfAbsent(List.of(
                    new Player("p1", "Ada", 10), new Player("p2", "Grace", 20), new Player("p1", "AdaDup", 99)));
            assertEquals(3, initial.size());
            assertTrue(initial.get(0).inserted());
            assertTrue(initial.get(1).inserted());
            assertTrue(initial.get(2).conflicted());
            assertEquals("Ada", players.findById("p1").orElseThrow().name());

            List<MutationResult> upserted =
                    players.upsert(List.of(new Player("p1", "Ada Lovelace", 15), new Player("p3", "Linus", 30)));
            assertEquals(2, upserted.size());
            assertEquals(1L, upserted.get(0).changedRows());
            assertEquals(1L, upserted.get(1).changedRows());
            assertEquals("Ada Lovelace", players.findById("p1").orElseThrow().name());
            assertEquals(30, players.findById("p3").orElseThrow().score());

            var score = FieldRef.of(Player.class, "score", Integer.class);
            players.updateById(
                    "p1", TypedMutation.builder(Player.class).max(score, 5).build());
            assertEquals(15, players.findById("p1").orElseThrow().score());
            players.updateById(
                    "p1", TypedMutation.builder(Player.class).max(score, 50).build());
            assertEquals(50, players.findById("p1").orElseThrow().score());
            players.updateById(
                    "p1", TypedMutation.builder(Player.class).min(score, 25).build());
            assertEquals(25, players.findById("p1").orElseThrow().score());
        }
    }

    @Test
    void conditionalUpsertReturningMultiColumnAndExpressionMutations() {
        try (Tava tava = Tava.open(Sqlite.memory("cond-upsert"))) {
            tava.plan(Schema.of(Player.class, Vote.class)).apply();
            tava.entityHandle(Player.class).insert(new Player("p1", "Ada", 0));

            var votes = tava.records("votes");
            Identity key = Identity.of("id", 1L);
            EntityRecord insert = EntityRecord.builder()
                    .set("id", 1L)
                    .set("playerId", "p1")
                    .set("playerName", "Ada")
                    .set("day", 10)
                    .set("total", 1)
                    .set("streak", 1)
                    .set("bestStreak", 1)
                    .build();
            Mutation update = Mutation.builder()
                    .increment(FieldRef.of("total", Integer.class), 1)
                    .set("day", 11)
                    .set("streak", 2)
                    .max("bestStreak", 2)
                    .build();

            Optional<EntityRecord> first = votes.upsertReturning(
                    key, insert, update, Predicate.lt("day", 11), List.of("total", "streak", "bestStreak"));
            assertTrue(first.isPresent());
            assertEquals(1, first.get().get("total"));

            Optional<EntityRecord> second = votes.upsertReturning(
                    key, insert, update, Predicate.lt("day", 11), List.of("total", "streak", "bestStreak"));
            assertTrue(second.isPresent());
            assertEquals(2, second.get().get("total"));
            assertEquals(2, second.get().get("streak"));
            assertEquals(2, second.get().get("bestStreak"));

            Optional<EntityRecord> skipped = votes.upsertReturning(
                    key, insert, update, Predicate.lt("day", 11), List.of("total", "streak", "bestStreak"));
            assertTrue(skipped.isEmpty());

            var voteHandle = tava.entityHandle(Vote.class);
            Optional<VoteStats> projected = voteHandle.upsertReturning(
                    key,
                    new Vote(1L, "p1", "Ada", 12, 1, 1, 1),
                    Mutation.builder()
                            .increment(FieldRef.of("total", Integer.class), 1)
                            .set("day", 12)
                            .set("streak", 3)
                            .max("bestStreak", 3)
                            .build(),
                    Predicate.lt("day", 12),
                    VoteStats.class);
            assertEquals(new VoteStats(3, 3, 3), projected.orElseThrow());

            MutationResult unchanged =
                    voteHandle.upsert(new Vote(1L, "p1", "Ada", 12, 99, 99, 99), Predicate.lt("day", 12));
            assertTrue(unchanged.unchanged());
        }
    }

    @Test
    void aggregationConditionalMetricsSessionSqlAndTypedErgonomics() throws Exception {
        try (Tava tava = Tava.open(Sqlite.memory("agg-session"))) {
            tava.plan(Schema.of(Player.class)).apply();
            var players = tava.entityHandle(Player.class);
            players.insert(List.of(
                    new Player("p1", "Alice", 10),
                    new Player("p2", "alice", 20),
                    new Player("p3", "Bob", 30),
                    new Player("p4", "Charlie", 5)));

            var nameRef = FieldRef.of(Player.class, "name", String.class);
            var scoreRef = FieldRef.of(Player.class, "score", Integer.class);
            var idRef = FieldRef.of(Player.class, "id", String.class);

            assertEquals(2L, players.count(nameRef.eqIgnoreCase("ALICE")));
            assertEquals(2L, players.count(nameRef.startsWithIgnoreCase("al")));
            assertEquals(1L, players.count(nameRef.containsIgnoreCase("OB")));
            assertEquals(2L, players.count(nameRef.eqIgnoreCase("ALICE").not()));

            List<EntityRecord> agg = players.aggregate(TypedAggregation.builder(Player.class)
                    .count("total")
                    .countWhere("highCount", scoreRef.gte(20))
                    .sum("totalScore", scoreRef)
                    .sumWhere("highScore", scoreRef, scoreRef.gte(20))
                    .min("minScore", scoreRef)
                    .max("maxScore", scoreRef)
                    .build());
            assertEquals(1, agg.size());
            assertEquals(4, ((Number) agg.getFirst().get("total")).intValue());
            assertEquals(2, ((Number) agg.getFirst().get("highCount")).intValue());
            assertEquals(65, ((Number) agg.getFirst().get("totalScore")).intValue());
            assertEquals(50, ((Number) agg.getFirst().get("highScore")).intValue());

            TypedQuery<Player> pageQuery = players.query()
                    .sort(scoreRef.desc(), idRef.asc())
                    .limit(2)
                    .offset(1)
                    .build();
            var page = players.findPage(pageQuery, PlayerSummary.class);
            assertEquals(
                    List.of("p2", "p1"),
                    page.items().stream().map(PlayerSummary::id).toList());
            assertEquals(
                    "p2",
                    players.findFirst(pageQuery, PlayerSummary.class)
                            .orElseThrow()
                            .id());
            assertEquals(
                    List.of("p3", "p2", "p1", "p4"),
                    players.stream(
                                    players.query()
                                            .sort(scoreRef.desc(), idRef.asc())
                                            .build(),
                                    PlayerSummary.class)
                            .map(PlayerSummary::id)
                            .toList());
            var cursor =
                    players.pages(players.query().sort(idRef.asc()).limit(2).build(), PlayerSummary.class);
            assertEquals(2, cursor.next().items().size());
            assertEquals(2, cursor.next().items().size());
            assertFalse(cursor.hasNext());

            AtomicInteger distinctConns = new AtomicInteger();
            tava.readOnly(ro -> {
                Connection c1 = ro.nativeAccess().withNative(Connection.class, SqliteFeaturesTest::unwrap);
                Connection c2 = ro.nativeAccess().withNative(Connection.class, SqliteFeaturesTest::unwrap);
                assertSame(c1, c2);
                distinctConns.incrementAndGet();
                assertEquals(4L, ro.entityHandle(Player.class).count(TypedQuery.Filter.all()));
                assertThrows(
                        TavaException.Capability.class,
                        () -> ro.entityHandle(Player.class).insert(new Player("p5", "Denied", 1)));
                return null;
            });
            assertEquals(1, distinctConns.get());

            long changed = tava.executeSql(
                    "UPDATE \"players\" SET \"score\" = \"score\" + ? WHERE \"id\" = ?", List.of(5, "p4"));
            assertEquals(1L, changed);
            var sqlResult = tava.querySqlAsync(
                            "SELECT \"id\", \"name\" FROM \"players\" WHERE \"id\" = ?",
                            List.of("p4"),
                            PlayerSummary.class)
                    .get(5, TimeUnit.SECONDS);
            assertEquals("Charlie", sqlResult.getFirst().name());
            assertEquals(10, players.findById("p4").orElseThrow().score());
            assertEquals(
                    1L,
                    tava.updateSqlAsync("DELETE FROM \"players\" WHERE \"id\" = ?", List.of("p4"))
                            .get(5, TimeUnit.SECONDS));

            Schema extended = Schema.builder()
                    .entity("players", entity -> {
                        entity.string("id").identity();
                        entity.string("name").notNull().collation("NOCASE");
                        entity.integer("score").notNull().defaultValue("0");
                        entity.string("bio");
                    })
                    .build();
            tava.plan(extended).apply();
            tava.records("players")
                    .insert(EntityRecord.builder()
                            .set("id", "p5")
                            .set("name", "Eve")
                            .set("score", 40)
                            .set("bio", "cryptographer")
                            .build());
            assertEquals(
                    "cryptographer",
                    tava.records("players")
                            .findById(Identity.of("id", "p5"))
                            .orElseThrow()
                            .get("bio"));
        }
    }

    @Test
    void primitiveGeneratedIdentityBatchInsertAndNullableUpsert() {
        var template = new JdbcProfile.StatementTemplate("SELECT ?", Arrays.asList((Object) null), false);
        assertEquals(1, template.parameters().size());
        assertNull(template.parameters().getFirst());
        assertThrows(
                UnsupportedOperationException.class, () -> template.parameters().add("x"));

        var expr = new JdbcProfile.MutationExpression("COALESCE(x, ?)", Arrays.asList((Object) null));
        assertEquals(1, expr.parameters().size());
        assertNull(expr.parameters().getFirst());
        assertThrows(
                UnsupportedOperationException.class, () -> expr.parameters().add("x"));

        try (Tava tava = Tava.open(Sqlite.memory("primitive-id-and-null-upsert"))) {
            tava.plan(Schema.of(PrimitiveVote.class, VoteTotal.class)).apply();

            var primitiveVotes = tava.entityHandle(PrimitiveVote.class);
            List<PrimitiveVote> inserted =
                    primitiveVotes.insert(List.of(new PrimitiveVote(0L, "Ada", 1), new PrimitiveVote(0L, "Grace", 2)));
            assertEquals(
                    List.of(1L, 2L), inserted.stream().map(PrimitiveVote::id).toList());

            PrimitiveVote single = primitiveVotes.insert(new PrimitiveVote(0L, "Linus", 3));
            assertEquals(3L, single.id());

            long returnedKey =
                    primitiveVotes.insertReturningKey(new PrimitiveVote(0L, "Margaret", 4), "id", Long.class);
            assertEquals(4L, returnedKey);

            List<PrimitiveVote> explicit = primitiveVotes.insert(
                    List.of(new PrimitiveVote(100L, "Ken", 5), new PrimitiveVote(101L, "Dennis", 6)));
            assertEquals(
                    List.of(100L, 101L),
                    explicit.stream().map(PrimitiveVote::id).toList());

            var totals = tava.entityHandle(VoteTotal.class);
            MutationResult firstInsert = totals.upsert(new VoteTotal("p1", 1, null));
            assertEquals(1L, firstInsert.changedRows());
            VoteTotal loaded = totals.findById("p1").orElseThrow();
            assertEquals(1, loaded.total());
            assertNull(loaded.lastDay());

            MutationResult conflictUpdateWithNull = totals.upsert(new VoteTotal("p1", 2, null));
            assertEquals(1L, conflictUpdateWithNull.changedRows());
            assertEquals(2, totals.findById("p1").orElseThrow().total());
            assertNull(totals.findById("p1").orElseThrow().lastDay());

            List<MutationResult> batchUpsertWithNull =
                    totals.upsert(List.of(new VoteTotal("p1", 3, 10), new VoteTotal("p3", 1, null)));
            assertEquals(2, batchUpsertWithNull.size());
            assertEquals(10, totals.findById("p1").orElseThrow().lastDay());
            assertNull(totals.findById("p3").orElseThrow().lastDay());

            Optional<VoteTotal> returning = totals.upsertReturning(
                    Identity.of("playerId", "p2"),
                    new VoteTotal("p2", 5, null),
                    Mutation.builder().set("total", 6).set("lastDay", null).build(),
                    null,
                    VoteTotal.class);
            assertEquals(new VoteTotal("p2", 5, null), returning.orElseThrow());
        }
    }

    private static Connection unwrap(Connection connection) {
        try {
            Connection underlying = connection.getMetaData().getConnection();
            return underlying != null ? underlying : connection;
        } catch (SQLException failure) {
            return connection;
        }
    }

    private static final class SimpleDataSource implements DataSource {
        private final String url;

        private SimpleDataSource(String url) {
            this.url = url;
        }

        @Override
        public Connection getConnection() throws SQLException {
            return DriverManager.getConnection(url);
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return DriverManager.getConnection(url, username, password);
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter out) {}

        @Override
        public void setLoginTimeout(int seconds) {}

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getGlobal();
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            throw new SQLException("Not a wrapper");
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return false;
        }
    }
}
