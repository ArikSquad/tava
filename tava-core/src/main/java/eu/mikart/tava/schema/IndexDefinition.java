package eu.mikart.tava.schema;

import eu.mikart.tava.query.Sort;
import java.util.List;
import java.util.Map;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Schema metadata for an index on one or more entity fields.
 *
 * @param name index name
 * @param fields names of the indexed fields
 * @param unique whether the index enforces uniqueness
 * @param settings adapter-specific index settings
 */
public record IndexDefinition(
        @NotNull String name,
        @NotNull List<String> fields,
        boolean unique,
        @NotNull Map<String, Object> settings) {
    /** Prefix in {@link #settings()} for per-column sort direction ({@code "ASC"} or {@code "DESC"}). */
    public static final String DIRECTION_PREFIX = "direction.";

    /** Prefix in {@link #settings()} for per-column collation name (e.g. {@code "NOCASE"}). */
    public static final String COLLATION_PREFIX = "collation.";

    /** Prefix in {@link #settings()} for per-column functional index expression (e.g. {@code "LOWER(name)"}). */
    public static final String EXPRESSION_PREFIX = "expression.";

    /**
     * Creates index metadata and validates its name and field list.
     *
     * @param name index name
     * @param fields names of the indexed fields
     * @param unique whether the index enforces uniqueness
     * @param settings adapter-specific index settings; {@code null} is treated as empty
     * @throws IllegalArgumentException if the name is blank or no fields are supplied
     * @throws NullPointerException if fields contains {@code null} or settings contains a null key or value
     */
    public IndexDefinition {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("index name is required");
        fields = List.copyOf(fields);
        if (fields.isEmpty()) throw new IllegalArgumentException("index requires fields");
        settings = settings == null ? Map.of() : Map.copyOf(settings);
    }

    /**
     * Returns the configured sort direction for the named indexed field, defaulting to {@link Sort.Direction#ASC}.
     *
     * @param field indexed field name
     * @return sort direction
     */
    public @NotNull Sort.Direction direction(final @NotNull String field) {
        Object value = settings.get(DIRECTION_PREFIX + field);
        return value == null ? Sort.Direction.ASC : Sort.Direction.valueOf(value.toString());
    }

    /**
     * Returns the configured collation for the named indexed field, or {@code null} if unspecified.
     *
     * @param field indexed field name
     * @return collation name, or {@code null}
     */
    public @Nullable String collation(final @NotNull String field) {
        Object value = settings.get(COLLATION_PREFIX + field);
        if (value == null) return null;
        String text = value.toString();
        return text.isBlank() ? null : text;
    }

    /**
     * Returns the configured functional/expression index SQL for the named field, or {@code null} if unspecified.
     *
     * @param field indexed field name
     * @return SQL expression, or {@code null}
     */
    public @Nullable String expression(final @NotNull String field) {
        Object value = settings.get(EXPRESSION_PREFIX + field);
        if (value == null) return null;
        String text = value.toString();
        return text.isBlank() ? null : text;
    }
}
