package eu.mikart.tava.mysql;

import eu.mikart.tava.jdbc.IndexExpressions;
import eu.mikart.tava.jdbc.JdbcAdapter;
import eu.mikart.tava.jdbc.JdbcProfile;
import eu.mikart.tava.jdbc.StandardJdbcProfile;
import eu.mikart.tava.query.Mutation;
import eu.mikart.tava.query.Sort;
import eu.mikart.tava.schema.FieldDefinition;
import eu.mikart.tava.schema.GeneratedValue;
import eu.mikart.tava.schema.IndexDefinition;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import javax.sql.DataSource;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** Factory methods for MySQL and MariaDB adapters. */
public final class MySql {
    private MySql() {}

    /**
     * Creates a MySQL adapter using application-managed JDBC connections.
     *
     * @param dataSource connection pool or other JDBC data source
     * @return adapter backed by the data source
     * @since 1.3.0
     */
    public static @NotNull JdbcAdapter connect(final @NotNull DataSource dataSource) {
        Objects.requireNonNull(dataSource, "dataSource");
        return new JdbcAdapter(new Profile("mysql"), dataSource::getConnection);
    }

    /**
     * Creates a MySQL adapter using a JDBC connection URL.
     *
     * @param url JDBC connection URL
     * @param user database user
     * @param password database password
     * @return adapter that owns the opened connections
     */
    public static @NotNull JdbcAdapter connect(
            final @NotNull String url, final @NotNull String user, final @NotNull String password) {
        return JdbcAdapter.driverManager(new Profile("mysql"), url, user, password);
    }

    /**
     * Creates a MariaDB adapter using application-managed JDBC connections.
     *
     * @param dataSource connection pool or other JDBC data source
     * @return adapter backed by the data source
     * @since 1.3.0
     */
    public static @NotNull JdbcAdapter mariaDb(final @NotNull DataSource dataSource) {
        Objects.requireNonNull(dataSource, "dataSource");
        return new JdbcAdapter(new Profile("mariadb"), dataSource::getConnection);
    }

    /**
     * Creates a MariaDB adapter using a JDBC connection URL.
     *
     * @param url JDBC connection URL
     * @param user database user
     * @param password database password
     * @return adapter that owns the opened connections
     */
    public static @NotNull JdbcAdapter mariaDb(
            final @NotNull String url, final @NotNull String user, final @NotNull String password) {
        return JdbcAdapter.driverManager(new Profile("mariadb"), url, user, password);
    }

    /**
     * Creates a MySQL adapter from connection parameters.
     *
     * @param host database host
     * @param port database port
     * @param database database name
     * @param user database user
     * @param password database password
     * @return adapter that owns the opened connections
     */
    public static @NotNull JdbcAdapter connect(
            final @NotNull String host,
            final int port,
            final @NotNull String database,
            final @NotNull String user,
            final @NotNull String password) {
        return connect("jdbc:mysql://" + host + ":" + port + "/" + database, user, password);
    }

    private static final class Profile extends StandardJdbcProfile {
        private Profile(final @NotNull String name) {
            super(name, '`', true);
        }

        @Override
        public @NotNull String type(final @NotNull FieldDefinition field) {
            return switch (field.type().logicalType()) {
                case JSON -> "JSON";
                case BINARY -> "LONGBLOB";
                default -> super.type(field);
            };
        }

        @Override
        public String insertDefaultValues(String entity, String keyColumn) {
            return "INSERT INTO " + quote(entity) + " () VALUES ()";
        }

        @Override
        public @NotNull String identityClause(final @NotNull FieldDefinition field) {
            return field.generated() == GeneratedValue.IDENTITY ? "AUTO_INCREMENT" : "";
        }

        @Override
        public @NotNull String charsetClause(@NotNull String charset) {
            return " CHARACTER SET " + charset;
        }

        @Override
        public @NotNull String dropIndex(@NotNull String entity, @NotNull String index) {
            return "DROP INDEX " + quote(index) + " ON " + quote(entity);
        }

        @Override
        public @NotNull String insertIfAbsentSql(@NotNull String entity, @NotNull List<String> fields) {
            return "INSERT IGNORE" + insertPrefix(entity, fields).substring("INSERT".length());
        }

        @Override
        public @Nullable JdbcProfile.StatementTemplate upsertSql(
                @NotNull String entity,
                @NotNull List<String> conflictKeys,
                @NotNull List<String> insertFields,
                @NotNull List<Object> insertValues,
                @NotNull Mutation update,
                @Nullable String conditionSql,
                @NotNull List<Object> conditionParameters) {
            if (conditionSql != null && !conditionSql.isBlank()) return null;
            if (update.values().isEmpty() && update.operations().isEmpty()) {
                return new StatementTemplate(insertIfAbsentSql(entity, insertFields), insertValues, false);
            }
            StringBuilder sql =
                    new StringBuilder(insertPrefix(entity, insertFields)).append(" ON DUPLICATE KEY UPDATE ");
            List<Object> params = new ArrayList<>(insertValues);
            appendAssignments(entity, update, sql, params);
            return new StatementTemplate(sql.toString(), params, true);
        }

        @Override
        public @NotNull List<IndexDefinition> indexes(
                @NotNull Connection connection,
                @Nullable String catalog,
                @Nullable String schema,
                @NotNull String table)
                throws SQLException {
            String database = catalog != null && !catalog.isBlank()
                    ? catalog
                    : (schema != null && !schema.isBlank() ? schema : connection.getCatalog());
            if (database == null || database.isBlank()) {
                return super.indexes(connection, catalog, schema, table);
            }
            try {
                return readStatistics(connection, database, table, true);
            } catch (SQLException failure) {
                if (failure.getErrorCode() == 1054 || "42S22".equals(failure.getSQLState())) {
                    return readStatistics(connection, database, table, false);
                }
                throw failure;
            }
        }

        private List<IndexDefinition> readStatistics(
                Connection connection, String database, String table, boolean includeExpression) throws SQLException {
            String sql = "SELECT INDEX_NAME, NON_UNIQUE, SEQ_IN_INDEX, COLUMN_NAME, "
                    + (includeExpression ? "EXPRESSION, " : "")
                    + "COLLATION "
                    + "FROM INFORMATION_SCHEMA.STATISTICS "
                    + "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? "
                    + "ORDER BY INDEX_NAME, SEQ_IN_INDEX";
            Map<String, List<String>> indexFields = new TreeMap<>();
            Map<String, Map<String, Object>> indexSettings = new HashMap<>();
            Map<String, Boolean> uniqueIndexes = new HashMap<>();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, database);
                statement.setString(2, table);
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        String indexName = result.getString("INDEX_NAME");
                        if (indexName == null || indexName.isBlank()) continue;
                        boolean unique = result.getInt("NON_UNIQUE") == 0;
                        int position = result.getInt("SEQ_IN_INDEX");
                        String column = result.getString("COLUMN_NAME");
                        String expression = includeExpression ? result.getString("EXPRESSION") : null;
                        String directionCode = result.getString("COLLATION");

                        List<String> fields = indexFields.computeIfAbsent(indexName, ignored -> new ArrayList<>());
                        Map<String, Object> settings =
                                indexSettings.computeIfAbsent(indexName, ignored -> new LinkedHashMap<>());
                        uniqueIndexes.put(indexName, unique);

                        List<String> unverified = new ArrayList<>();
                        String fieldKey;
                        if (column != null && !column.isBlank()) {
                            fieldKey = fields.contains(column) ? "__col_" + position : column;
                        } else {
                            fieldKey = "__expr_" + position;
                            if (expression != null && !expression.isBlank()) {
                                settings.put(IndexDefinition.EXPRESSION_PREFIX + fieldKey, expression);
                            } else {
                                unverified.add("expression");
                            }
                        }
                        fields.add(fieldKey);

                        if ("D".equalsIgnoreCase(directionCode)) {
                            settings.put(IndexDefinition.DIRECTION_PREFIX + fieldKey, Sort.Direction.DESC.name());
                        } else if (!"A".equalsIgnoreCase(directionCode)) {
                            unverified.add("direction");
                        }

                        if (!unverified.isEmpty()) {
                            settings.put(IndexExpressions.UNVERIFIED_PREFIX + fieldKey, String.join(",", unverified));
                        }
                    }
                }
            }
            List<IndexDefinition> indexes = new ArrayList<>(indexFields.size());
            indexFields.forEach((name, fields) -> indexes.add(new IndexDefinition(
                    name,
                    fields,
                    uniqueIndexes.getOrDefault(name, false),
                    indexSettings.getOrDefault(name, Map.of()))));
            return List.copyOf(indexes);
        }
    }
}
