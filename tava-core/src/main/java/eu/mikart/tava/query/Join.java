package eu.mikart.tava.query;

import java.util.Objects;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Describes a SQL join between the queried entity and another table.
 *
 * @param type join kind
 * @param table target table name
 * @param alias optional alias for the joined table
 * @param leftField field on the queried table
 * @param rightField field on the joined table
 */
public record Join(
        @NotNull Type type,
        @NotNull String table,
        @Nullable String alias,
        @NotNull String leftField,
        @NotNull String rightField) {
    /** Supported SQL join types. */
    public enum Type {
        /** Inner join. */
        INNER,
        /** Left outer join. */
        LEFT,
        /** Right outer join. */
        RIGHT
    }

    /** Validates required join fields. */
    public Join {
        Objects.requireNonNull(type, "type");
        if (table == null || table.isBlank()) throw new IllegalArgumentException("join table is required");
        if (leftField == null || leftField.isBlank()) throw new IllegalArgumentException("leftField is required");
        if (rightField == null || rightField.isBlank()) throw new IllegalArgumentException("rightField is required");
        alias = alias != null && alias.isBlank() ? null : alias;
    }

    /**
     * Creates an {@code INNER JOIN}.
     *
     * @param table target table name
     * @param leftField field on the queried table
     * @param rightField field on the joined table
     * @return inner join specification
     */
    public static @NotNull Join inner(@NotNull String table, @NotNull String leftField, @NotNull String rightField) {
        return new Join(Type.INNER, table, null, leftField, rightField);
    }

    /**
     * Creates a {@code LEFT JOIN}.
     *
     * @param table target table name
     * @param leftField field on the queried table
     * @param rightField field on the joined table
     * @return left join specification
     */
    public static @NotNull Join left(@NotNull String table, @NotNull String leftField, @NotNull String rightField) {
        return new Join(Type.LEFT, table, null, leftField, rightField);
    }

    /**
     * Returns a copy of this join with an alias.
     *
     * @param alias table alias
     * @return aliased join
     */
    public @NotNull Join as(@NotNull String alias) {
        return new Join(type, table, alias, leftField, rightField);
    }
}
