package eu.mikart.tava.jdbc;

import eu.mikart.tava.TavaException;
import eu.mikart.tava.capability.Capabilities;
import eu.mikart.tava.capability.Feature;
import eu.mikart.tava.capability.SupportLevel;
import eu.mikart.tava.query.Mutation;
import eu.mikart.tava.schema.FieldDefinition;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** Basic JDBC dialect profile configured by adapter modules. */
public class StandardJdbcProfile implements JdbcProfile {
    private final String name;
    private final char quote;
    private final boolean ifNotExists;

    /**
     * Creates a profile with one identifier quote character and optional conditional DDL.
     *
     * @param name stable adapter name
     * @param quote identifier quote character
     * @param ifNotExists whether table creation supports {@code IF NOT EXISTS}
     */
    public StandardJdbcProfile(final @NotNull String name, final char quote, final boolean ifNotExists) {
        this.name = name;
        this.quote = quote;
        this.ifNotExists = ifNotExists;
    }

    @Override
    public @NotNull String name() {
        return name;
    }

    @Override
    public @NotNull String quote(final @NotNull String identifier) {
        if (!validIdentifier(identifier)) throw new IllegalArgumentException("Invalid identifier: " + identifier);
        String delimiter = String.valueOf(quote);
        return quote + identifier.replace(delimiter, delimiter + delimiter) + quote;
    }

    /**
     * Checks whether an identifier uses the supported quoted identifier syntax.
     *
     * @param identifier identifier to validate
     * @return {@code true} when the identifier is non-empty and contains no NUL character
     */
    protected static boolean validIdentifier(final String identifier) {
        return identifier != null && !identifier.isEmpty() && identifier.indexOf(0) < 0;
    }

    /** @return SQL type corresponding to the field's logical type */
    @Override
    public @NotNull String type(final @NotNull FieldDefinition field) {
        return switch (field.type().logicalType()) {
            case STRING ->
                "VARCHAR(" + (field.type().length() == null ? 255 : field.type().length()) + ")";
            case TEXT, JSON -> "TEXT";
            case INT32 -> "INTEGER";
            case INT64 -> "BIGINT";
            case FLOAT64 -> "DOUBLE PRECISION";
            case DECIMAL ->
                "DECIMAL(" + field.type().precision() + "," + field.type().scale() + ")";
            case BOOLEAN -> "BOOLEAN";
            case UUID -> "VARCHAR(36)";
            case INSTANT -> "TIMESTAMP";
            case LOCAL_DATE -> "DATE";
            case LOCAL_DATE_TIME -> "TIMESTAMP";
            case BINARY -> "BLOB";
        };
    }

    @Override
    public @NotNull String identityClause(final @NotNull FieldDefinition field) {
        return "";
    }

    @Override
    public boolean supportsIfNotExists() {
        return ifNotExists;
    }

    @Override
    public @NotNull Capabilities capabilities() {
        return Capabilities.builder(name)
                .supported(
                        Feature.SCHEMA_ENFORCEMENT,
                        Feature.UNIQUE_CONSTRAINTS,
                        Feature.FOREIGN_KEYS,
                        Feature.SECONDARY_INDEXES,
                        Feature.TRANSACTIONS,
                        Feature.CONDITIONAL_WRITES,
                        Feature.AGGREGATION,
                        Feature.SORTING,
                        Feature.PAGINATION,
                        Feature.PROJECTION,
                        Feature.GENERATED_VALUES,
                        Feature.JSON,
                        Feature.BINARY,
                        Feature.BULK_READ,
                        Feature.BULK_WRITE,
                        Feature.ATOMIC_BULK_WRITE)
                .set(Feature.JOINS, SupportLevel.NATIVE_ONLY, "Use native SQL joins")
                .set(Feature.TTL, SupportLevel.NATIVE_ONLY, "Use native database facilities")
                .set(Feature.FULL_TEXT, SupportLevel.NATIVE_ONLY, "Use native database facilities")
                .build();
    }

    /**
     * Builds an {@code INSERT INTO ... (...) VALUES (...)} SQL prefix for use by dialect upsert/insertIfAbsent hooks.
     *
     * @param entity table name
     * @param fields ordered column names
     * @return parameterized insert SQL
     */
    protected final @NotNull String insertPrefix(@NotNull String entity, @NotNull List<String> fields) {
        return "INSERT INTO " + quote(entity) + " ("
                + fields.stream().map(this::quote).collect(Collectors.joining(", ")) + ") VALUES ("
                + String.join(", ", Collections.nCopies(fields.size(), "?")) + ")";
    }

    /**
     * Builds a PostgreSQL/SQLite-compatible {@code ON CONFLICT (...) DO UPDATE/DO NOTHING [WHERE ...] [RETURNING ...]}
     * statement template.
     *
     * @param entity table name
     * @param conflictKeys conflict target columns
     * @param insertFields ordered insert columns
     * @param insertValues ordered insert values
     * @param update conflict update mutation
     * @param conditionSql optional table-qualified {@code WHERE} clause for {@code DO UPDATE}
     * @param conditionParameters bound parameters for {@code conditionSql}
     * @param returnColumns optional columns to include in {@code RETURNING}
     * @return statement template
     */
    protected final @NotNull StatementTemplate onConflictUpsert(
            @NotNull String entity,
            @NotNull List<String> conflictKeys,
            @NotNull List<String> insertFields,
            @NotNull List<Object> insertValues,
            @NotNull Mutation update,
            @Nullable String conditionSql,
            @NotNull List<Object> conditionParameters,
            @NotNull List<String> returnColumns) {
        StringBuilder sql = new StringBuilder(insertPrefix(entity, insertFields));
        String target = conflictKeys.stream().map(this::quote).collect(Collectors.joining(", "));
        List<Object> params = new ArrayList<>(insertValues);
        boolean noChanges = update.values().isEmpty() && update.operations().isEmpty();
        if (noChanges && returnColumns.isEmpty()) {
            sql.append(" ON CONFLICT (").append(target).append(") DO NOTHING");
        } else {
            sql.append(" ON CONFLICT (").append(target).append(") DO UPDATE SET ");
            if (noChanges) {
                String firstKey = quote(conflictKeys.getFirst());
                sql.append(firstKey).append(" = excluded.").append(firstKey);
            } else {
                appendAssignments(entity, update, sql, params);
            }
            if (conditionSql != null && !conditionSql.isBlank()) {
                sql.append(" WHERE ").append(conditionSql);
                params.addAll(conditionParameters);
            }
        }
        if (!returnColumns.isEmpty()) {
            String quotedTable = quote(entity);
            sql.append(" RETURNING ")
                    .append(returnColumns.stream()
                            .map(column -> quotedTable + "." + quote(column))
                            .collect(Collectors.joining(", ")));
        }
        return new StatementTemplate(sql.toString(), params, false);
    }

    /**
     * Appends {@code SET} assignments for a {@link Mutation} to {@code sql} and collects bound parameters in order.
     *
     * @param entity table name
     * @param mutation mutation to translate
     * @param sql target SQL buffer
     * @param parameters parameter accumulator
     */
    protected final void appendAssignments(
            @NotNull String entity,
            @NotNull Mutation mutation,
            @NotNull StringBuilder sql,
            @NotNull List<Object> parameters) {
        String quotedTable = quote(entity);
        List<String> assignments =
                new ArrayList<>(mutation.values().size() + mutation.operations().size());
        for (var entry : mutation.values().entrySet()) {
            assignments.add(quote(entry.getKey()) + " = ?");
            parameters.add(entry.getValue());
        }
        for (var entry : mutation.operations().entrySet()) {
            String quotedField = quote(entry.getKey());
            Mutation.Operation op = entry.getValue();
            if (op.kind() == Mutation.Kind.INCREMENT) {
                assignments.add(quotedField + " = " + quotedTable + "." + quotedField + " + ?");
                parameters.add(op.value());
                continue;
            }
            MutationExpression expr = expressionMutation(quotedTable, quotedField, op);
            if (expr == null) expr = collectionMutation(quotedTable + "." + quotedField, op);
            if (expr == null) {
                throw new TavaException.Capability(
                        name() + " does not support " + op.kind() + " database-side mutations");
            }
            assignments.add(quotedField + " = " + expr.sql());
            parameters.addAll(expr.parameters());
        }
        sql.append(String.join(", ", assignments));
    }
}
