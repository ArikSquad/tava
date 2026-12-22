package eu.mikart.tava.sqlserver;

import eu.mikart.tava.jdbc.JdbcAdapter;
import eu.mikart.tava.jdbc.StandardJdbcProfile;
import eu.mikart.tava.query.Mutation;
import eu.mikart.tava.query.Query;
import eu.mikart.tava.schema.FieldDefinition;
import eu.mikart.tava.schema.GeneratedValue;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Range;

/** Factory methods for Microsoft SQL Server adapters. */
public final class SqlServer {
    private SqlServer() {}

    /**
     * Creates a SQL Server adapter using application-managed JDBC connections.
     *
     * @param dataSource connection pool or other JDBC data source
     * @return adapter backed by the data source
     * @since 1.3.0
     */
    public static @NotNull JdbcAdapter connect(final @NotNull DataSource dataSource) {
        Objects.requireNonNull(dataSource, "dataSource");
        return new JdbcAdapter(new Profile(), dataSource::getConnection);
    }

    /**
     * Creates a SQL Server adapter using a JDBC connection URL.
     *
     * @param url JDBC connection URL
     * @param user database user
     * @param password database password
     * @return adapter that owns the opened connections
     */
    public static @NotNull JdbcAdapter connect(
            final @NotNull String url, final @NotNull String user, final @NotNull String password) {
        return JdbcAdapter.driverManager(new Profile(), url, user, password);
    }

    private static final class Profile extends StandardJdbcProfile {
        private Profile() {
            super("sqlserver", '"', false);
        }

        @Override
        public @NotNull String quote(final @NotNull String identifier) {
            if (!validIdentifier(identifier)) throw new IllegalArgumentException("Invalid identifier: " + identifier);
            return "[" + identifier.replace("]", "]]") + "]";
        }

        @Override
        public @NotNull String type(final @NotNull FieldDefinition field) {
            return switch (field.type().logicalType()) {
                case UUID -> "UNIQUEIDENTIFIER";
                case JSON, TEXT -> "NVARCHAR(MAX)";
                case STRING ->
                    "NVARCHAR("
                            + (field.type().length() == null
                                    ? 255
                                    : field.type().length()) + ")";
                case FLOAT64 -> "FLOAT";
                case BOOLEAN -> "BIT";
                case BINARY -> "VARBINARY(MAX)";
                case INSTANT -> "DATETIMEOFFSET";
                default -> super.type(field);
            };
        }

        @Override
        public @NotNull String identityClause(final @NotNull FieldDefinition field) {
            return field.generated() == GeneratedValue.IDENTITY ? "IDENTITY(1,1)" : "";
        }

        @Override
        public @NotNull String pagination(
                final @Range(from = 1, to = Integer.MAX_VALUE) int limit,
                final @Range(from = 0, to = Integer.MAX_VALUE) int offset) {
            return " OFFSET " + offset + " ROWS FETCH NEXT " + limit + " ROWS ONLY";
        }

        @Override
        public String upsertKeyLookup(String entity, String column, String where) {
            return "SELECT " + quote(column) + " FROM " + quote(entity) + " WITH (UPDLOCK) WHERE " + where;
        }

        @Override
        public @NotNull String defaultPaginationOrder() {
            return " ORDER BY (SELECT NULL)";
        }

        @Override
        public @NotNull String renameEntity(@NotNull String from, @NotNull String to) {
            return "EXEC sp_rename " + unicodeLiteral(quote(from)) + ", " + renameTarget(to);
        }

        @Override
        public @NotNull String renameField(@NotNull String entity, @NotNull String from, @NotNull String to) {
            return "EXEC sp_rename " + unicodeLiteral(quote(entity) + "." + quote(from)) + ", " + renameTarget(to)
                    + ", 'COLUMN'";
        }

        @Override
        public @NotNull String dropIndex(@NotNull String entity, @NotNull String index) {
            return "DROP INDEX " + quote(index) + " ON " + quote(entity);
        }

        @Override
        public @Nullable MutationExpression expressionMutation(
                @NotNull String quotedTable, @NotNull String quotedField, @NotNull Mutation.Operation operation) {
            String qualified = quotedTable + "." + quotedField;
            return switch (operation.kind()) {
                case MAX ->
                    new MutationExpression(
                            "CASE WHEN " + qualified + " > ? THEN " + qualified + " ELSE ? END",
                            List.of(operation.value(), operation.value()));
                case MIN ->
                    new MutationExpression(
                            "CASE WHEN " + qualified + " < ? THEN " + qualified + " ELSE ? END",
                            List.of(operation.value(), operation.value()));
                default -> super.expressionMutation(quotedTable, quotedField, operation);
            };
        }

        @Override
        public @NotNull String lockClause(@NotNull Query.LockMode mode) {
            return "";
        }

        @Override
        public @NotNull String tableLockHint(@NotNull Query.LockMode mode) {
            return switch (mode) {
                case NONE -> "";
                case FOR_UPDATE -> " WITH (UPDLOCK, ROWLOCK)";
                case FOR_SHARE -> " WITH (HOLDLOCK)";
            };
        }

        private String renameTarget(String identifier) {
            if (!validIdentifier(identifier)) throw new IllegalArgumentException("Invalid identifier: " + identifier);
            return unicodeLiteral(identifier);
        }

        private String unicodeLiteral(String value) {
            return "N'" + value.replace("'", "''") + "'";
        }
    }
}
