package eu.mikart.tava.sqlite;

import eu.mikart.tava.query.Sort;
import eu.mikart.tava.schema.GeneratedValue;
import eu.mikart.tava.schema.ReferentialAction;
import eu.mikart.tava.schema.annotation.Check;
import eu.mikart.tava.schema.annotation.Collation;
import eu.mikart.tava.schema.annotation.Default;
import eu.mikart.tava.schema.annotation.Entity;
import eu.mikart.tava.schema.annotation.ForeignKey;
import eu.mikart.tava.schema.annotation.Generated;
import eu.mikart.tava.schema.annotation.Identity;
import eu.mikart.tava.schema.annotation.Index;
import eu.mikart.tava.schema.annotation.Required;
import org.jetbrains.annotations.Nullable;

final class SqliteTestModels {
    private SqliteTestModels() {}

    @Entity("players")
    record Player(
            @Identity String id,
            @Collation("NOCASE") @Required String name,
            @Default("0") @Check("score >= 0") int score) {}

    @Entity("votes")
    @Index(
            name = "idx_votes_recent",
            fields = {"playerName", "day"},
            directions = {Sort.Direction.ASC, Sort.Direction.DESC},
            collations = {"NOCASE"})
    record Vote(
            @Identity @Generated(GeneratedValue.IDENTITY) Long id,

            @ForeignKey(target = Player.class, onDelete = ReferentialAction.CASCADE)
            String playerId,

            @Collation("NOCASE") @Required String playerName,
            int day,
            int total,
            int streak,
            int bestStreak) {}

    record VoteStats(int total, int streak, int bestStreak) {}

    record PlayerSummary(String id, String name) {}

    @Entity("primitive_votes")
    record PrimitiveVote(
            @Identity @Generated(GeneratedValue.IDENTITY) long id, String playerName, int day) {}

    @Entity("vote_totals")
    record VoteTotal(
            @Identity String playerId, int total, @Nullable Integer lastDay) {}
}
