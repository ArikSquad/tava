package eu.mikart.tava.sqlite;

import eu.mikart.tava.TavaException;
import eu.mikart.tava.ValueCodecs;
import eu.mikart.tava.jdbc.IndexExpressions;
import eu.mikart.tava.jdbc.JdbcAdapter;
import eu.mikart.tava.jdbc.JdbcProfile;
import eu.mikart.tava.jdbc.StandardJdbcProfile;
import eu.mikart.tava.query.Mutation;
import eu.mikart.tava.query.Query;
import eu.mikart.tava.query.Sort;
import eu.mikart.tava.schema.EntityDefinition;
import eu.mikart.tava.schema.FieldDefinition;
import eu.mikart.tava.schema.GeneratedValue;
import eu.mikart.tava.schema.IndexDefinition;
import eu.mikart.tava.schema.LogicalType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** Creates SQLite JDBC adapters and database backups. */
public final class Sqlite {

    private Sqlite() {}

    /**
     * Creates an adapter backed by an externally managed SQLite data source. Configure connection PRAGMAs on the data
     * source or pool.
     *
     * @param dataSource source of SQLite connections
     * @return adapter that returns each connection to the data source after use
     * @since 1.3.2
     */
    public static @NotNull JdbcAdapter connect(final @NotNull DataSource dataSource) {
        Objects.requireNonNull(dataSource, "dataSource");
        return new JdbcAdapter(new Profile(), dataSource::getConnection);
    }

    /**
     * Creates an adapter backed by an externally managed SQLite data source and applies {@code options} PRAGMAs once
     * per physical connection (and {@code journal_mode} once per adapter).
     *
     * @param dataSource source of SQLite connections
     * @param options connection PRAGMA settings
     * @return adapter that returns each connection to the data source after use
     */
    public static @NotNull JdbcAdapter connect(
            final @NotNull DataSource dataSource, final @NotNull SqliteOptions options) {
        Objects.requireNonNull(dataSource, "dataSource");
        Objects.requireNonNull(options, "options");
        Set<Connection> configured = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
        AtomicBoolean journalApplied = new AtomicBoolean();
        return new JdbcAdapter(new Profile(), () -> {
            Connection connection = dataSource.getConnection();
            try {
                Connection key = unwrapPhysical(connection);
                boolean applyJournal = journalApplied.compareAndSet(false, true);
                if (configured.add(key)) {
                    SqliteConnectionPool.applyPragmas(connection, options, applyJournal);
                }
                return connection;
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.close();
                } catch (SQLException close) {
                    failure.addSuppressed(close);
                }
                throw failure;
            }
        });
    }

    private static Connection unwrapPhysical(Connection connection) {
        try {
            Connection underlying = connection.getMetaData().getConnection();
            return underlying != null ? underlying : connection;
        } catch (SQLException ignored) {
            return connection;
        }
    }

    /**
     * Creates an adapter for a SQLite database file using default connection options and a built-in connection pool.
     *
     * @param file database file path
     * @return SQLite JDBC adapter
     * @throws NullPointerException if {@code file} is {@code null}
     */
    public static @NotNull JdbcAdapter file(final @NotNull Path file) {
        return file(file, SqliteOptions.defaults());
    }

    /**
     * Creates an adapter for a SQLite database file using the supplied connection options and a built-in connection
     * pool that preserves WAL state across operations until {@link JdbcAdapter#close()}.
     *
     * @param file database file path
     * @param options connection PRAGMA settings
     * @return SQLite JDBC adapter
     * @throws NullPointerException if {@code file} is {@code null}
     */
    public static @NotNull JdbcAdapter file(final @NotNull Path file, final @NotNull SqliteOptions options) {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(options, "options");
        final String url = "jdbc:sqlite:" + file.toAbsolutePath();
        SqliteConnectionPool pool = new SqliteConnectionPool(url, options, null);
        return new JdbcAdapter(new Profile(), pool::borrow, pool::close);
    }

    /**
     * Opens a shared in-memory SQLite database using default memory-journal options.
     *
     * @param name name used to identify the shared in-memory database
     * @return SQLite JDBC adapter
     * @throws IllegalStateException if the database cannot be opened
     */
    public static @NotNull JdbcAdapter memory(final @NotNull String name) {
        return memory(
                name,
                SqliteOptions.builder()
                        .journalMode(SqliteOptions.JournalMode.MEMORY)
                        .build());
    }

    /**
     * Opens a shared in-memory SQLite database using the supplied connection options.
     *
     * @param name name used to identify the shared in-memory database
     * @param options connection PRAGMA settings
     * @return SQLite JDBC adapter
     * @throws IllegalStateException if the database cannot be opened
     * @throws NullPointerException if {@code options} is {@code null}
     */
    public static @NotNull JdbcAdapter memory(final @NotNull String name, final @NotNull SqliteOptions options) {
        final String url = "jdbc:sqlite:file:" + name + "?mode=memory&cache=shared";
        try {
            final var keepAlive = configured(DriverManager.getConnection(url), options);
            SqliteConnectionPool pool = new SqliteConnectionPool(url, options, keepAlive);
            return new JdbcAdapter(new Profile(), pool::borrow, pool::close);
        } catch (SQLException failure) {
            throw new IllegalStateException("Open SQLite memory database", failure);
        }
    }

    /**
     * Creates a consistent flat-file snapshot using SQLite's {@code VACUUM INTO} operation.
     *
     * @param database existing SQLite database file
     * @param target path for the new backup file
     * @throws IllegalArgumentException if the source file does not exist, the target already exists, or both paths are
     *     equal
     * @throws NullPointerException if {@code database} or {@code target} is {@code null}
     * @throws TavaException.Data if the backup fails
     */
    public static void backup(final @NotNull Path database, final @NotNull Path target) {
        backup(database, target, SqliteOptions.defaults());
    }

    /**
     * Creates a consistent flat-file snapshot using SQLite's {@code VACUUM INTO} operation.
     *
     * @param database existing SQLite database file
     * @param target path for the new backup file
     * @param options connection PRAGMA settings
     * @throws IllegalArgumentException if the source file does not exist, the target already exists, or both paths are
     *     equal
     * @throws NullPointerException if an argument is {@code null}
     * @throws TavaException.Data if the backup fails
     */
    public static void backup(
            final @NotNull Path database, final @NotNull Path target, final @NotNull SqliteOptions options) {
        Path source = database.toAbsolutePath();
        Path destination = target.toAbsolutePath();
        if (source.equals(destination))
            throw new IllegalArgumentException("Backup target must differ from the database");
        if (!Files.isRegularFile(source))
            throw new IllegalArgumentException("SQLite database does not exist: " + source);
        if (Files.exists(destination))
            throw new IllegalArgumentException("Backup target already exists: " + destination);
        try {
            Path parent = destination.getParent();
            if (parent != null) Files.createDirectories(parent);
            try (Connection connection = configured(DriverManager.getConnection("jdbc:sqlite:" + source), options);
                    var statement = connection.prepareStatement("VACUUM INTO ?")) {
                statement.setString(1, destination.toString());
                statement.execute();
            }
        } catch (SQLException | IOException failure) {
            throw new TavaException.Data("Back up SQLite database to " + destination, failure);
        }
    }

    private static Connection configured(Connection connection, SqliteOptions options) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys = " + (options.foreignKeys() ? "ON" : "OFF"));
            statement.execute("PRAGMA synchronous = " + options.synchronous().name());
            statement.execute("PRAGMA busy_timeout = " + options.busyTimeout().toMillis());
            statement.execute("PRAGMA journal_mode = " + options.journalMode().name());
            return connection;
        } catch (SQLException failure) {
            try {
                connection.close();
            } catch (SQLException close) {
                failure.addSuppressed(close);
            }
            throw failure;
        }
    }

    private static final class Profile extends StandardJdbcProfile {
        private Profile() {
            super("sqlite", '"', true);
        }

        @Override
        public @NotNull String type(final @NotNull FieldDefinition field) {
            return switch (field.type().logicalType()) {
                case INT32, INT64, BOOLEAN -> "INTEGER";
                case FLOAT64 -> "REAL";
                case BINARY -> "BLOB";
                case DECIMAL -> "NUMERIC";
                default -> "TEXT";
            };
        }

        @Override
        public @NotNull String identityClause(final @NotNull FieldDefinition field) {
            if (field.identity()
                    && field.generated() == GeneratedValue.IDENTITY
                    && (field.type().logicalType() == LogicalType.INT32
                            || field.type().logicalType() == LogicalType.INT64)) {
                return "PRIMARY KEY AUTOINCREMENT";
            }
            return "";
        }

        @Override
        public boolean inlinePrimaryKey(@NotNull EntityDefinition entity, @NotNull FieldDefinition field) {
            return entity.fields().stream().filter(FieldDefinition::identity).count() == 1
                    && !identityClause(field).isEmpty();
        }

        @Override
        public @NotNull String orderBy(
                @NotNull String quotedField, @NotNull Sort.Direction direction, boolean nullable) {
            // SQLite orders NULLs first on ASC and last on DESC natively, matching KeysetPagination without CASE WHEN.
            return quotedField + " " + direction;
        }

        @Override
        public @NotNull String ignoreCaseEquals(@NotNull String quotedField) {
            return quotedField + " = ? COLLATE NOCASE";
        }

        @Override
        public @NotNull String indexCollationClause(@NotNull String collation) {
            return " COLLATE " + collation;
        }

        @Override
        public @NotNull String defaultIndexCollation() {
            return "BINARY";
        }

        @Override
        public @NotNull List<IndexDefinition> indexes(
                @NotNull Connection connection,
                @Nullable String catalog,
                @Nullable String schema,
                @NotNull String table)
                throws SQLException {
            record SqliteIndexMeta(String name, boolean unique, boolean partial) {}
            record SqliteKeyRow(
                    int seqno,
                    int cid,
                    @Nullable String name,
                    boolean desc,
                    @Nullable String collation) {}

            Map<String, SqliteIndexMeta> indexMetas = new TreeMap<>();
            try (Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery("PRAGMA index_list(" + quote(table) + ")")) {
                while (result.next()) {
                    String indexName = result.getString("name");
                    if (indexName == null || indexName.isBlank()) continue;
                    indexMetas.put(
                            indexName,
                            new SqliteIndexMeta(
                                    indexName, result.getInt("unique") != 0, result.getInt("partial") != 0));
                }
            }

            List<IndexDefinition> indexes = new ArrayList<>(indexMetas.size());
            for (SqliteIndexMeta meta : indexMetas.values()) {
                List<SqliteKeyRow> keyRows = new ArrayList<>();
                try (Statement statement = connection.createStatement();
                        ResultSet result = statement.executeQuery("PRAGMA index_xinfo(" + quote(meta.name()) + ")")) {
                    while (result.next()) {
                        if (result.getInt("key") != 1) continue;
                        keyRows.add(new SqliteKeyRow(
                                result.getInt("seqno"),
                                result.getInt("cid"),
                                result.getString("name"),
                                result.getInt("desc") != 0,
                                result.getString("coll")));
                    }
                }
                if (keyRows.isEmpty()) continue;
                keyRows.sort(Comparator.comparingInt(SqliteKeyRow::seqno));

                boolean needsSql = keyRows.stream().anyMatch(row -> row.cid() < 0 || row.name() == null);
                List<IndexExpressions.ParsedKey> parsedKeys = null;
                if (needsSql) {
                    String createSql = null;
                    try (PreparedStatement statement = connection.prepareStatement(
                            "SELECT sql FROM sqlite_master WHERE type = 'index' AND tbl_name = ? AND name = ?")) {
                        statement.setString(1, table);
                        statement.setString(2, meta.name());
                        try (ResultSet result = statement.executeQuery()) {
                            if (result.next()) createSql = result.getString(1);
                        }
                    }
                    parsedKeys = IndexExpressions.parseCreateIndexKeys(createSql);
                    if (parsedKeys != null && parsedKeys.size() != keyRows.size()) {
                        parsedKeys = null;
                    }
                }

                List<String> fields = new ArrayList<>(keyRows.size());
                Map<String, Object> settings = new LinkedHashMap<>();
                if (meta.partial()) {
                    settings.put(IndexExpressions.UNVERIFIED_INDEX_KEY, "partial filter");
                }
                for (int i = 0; i < keyRows.size(); i++) {
                    SqliteKeyRow row = keyRows.get(i);
                    int position = i + 1;
                    String fieldKey;
                    if (row.cid() >= 0 && row.name() != null && !row.name().isBlank()) {
                        fieldKey = fields.contains(row.name()) ? "__col_" + position : row.name();
                    } else {
                        fieldKey = "__expr_" + position;
                        if (parsedKeys != null) {
                            settings.put(
                                    IndexDefinition.EXPRESSION_PREFIX + fieldKey,
                                    parsedKeys.get(i).expression());
                        } else {
                            settings.put(IndexExpressions.UNVERIFIED_PREFIX + fieldKey, "expression");
                        }
                    }
                    fields.add(fieldKey);
                    if (row.desc()) {
                        settings.put(IndexDefinition.DIRECTION_PREFIX + fieldKey, Sort.Direction.DESC.name());
                    }
                    if (row.collation() != null && !row.collation().isBlank()) {
                        settings.put(IndexDefinition.COLLATION_PREFIX + fieldKey, row.collation());
                    }
                }
                indexes.add(new IndexDefinition(meta.name(), fields, meta.unique(), settings));
            }
            return List.copyOf(indexes);
        }

        @Override
        public @NotNull String insertIfAbsentSql(@NotNull String entity, @NotNull List<String> fields) {
            return insertPrefix(entity, fields) + " ON CONFLICT DO NOTHING";
        }

        @Override
        public @NotNull JdbcProfile.StatementTemplate upsertSql(
                @NotNull String entity,
                @NotNull List<String> conflictKeys,
                @NotNull List<String> insertFields,
                @NotNull List<Object> insertValues,
                @NotNull Mutation update,
                @Nullable String conditionSql,
                @NotNull List<Object> conditionParameters) {
            return onConflictUpsert(
                    entity,
                    conflictKeys,
                    insertFields,
                    insertValues,
                    update,
                    conditionSql,
                    conditionParameters,
                    List.of());
        }

        @Override
        public @NotNull JdbcProfile.StatementTemplate upsertReturningSql(
                @NotNull String entity,
                @NotNull List<String> conflictKeys,
                @NotNull List<String> insertFields,
                @NotNull List<Object> insertValues,
                @NotNull Mutation update,
                @Nullable String conditionSql,
                @NotNull List<Object> conditionParameters,
                @NotNull List<String> returnColumns) {
            return onConflictUpsert(
                    entity,
                    conflictKeys,
                    insertFields,
                    insertValues,
                    update,
                    conditionSql,
                    conditionParameters,
                    returnColumns);
        }

        @Override
        public @Nullable MutationExpression expressionMutation(
                @NotNull String quotedTable, @NotNull String quotedField, @NotNull Mutation.Operation operation) {
            String qualified = quotedTable + "." + quotedField;
            return switch (operation.kind()) {
                case MAX -> new MutationExpression("MAX(" + qualified + ", ?)", List.of(operation.value()));
                case MIN -> new MutationExpression("MIN(" + qualified + ", ?)", List.of(operation.value()));
                default -> super.expressionMutation(quotedTable, quotedField, operation);
            };
        }

        @Override
        public String insertReturningKeySql(String entity, String insertSql, String keyColumn) {
            return insertSql + " RETURNING " + quote(entity) + "." + quote(keyColumn);
        }

        @Override
        public String upsertKeyLookup(String entity, String column, String where) {
            String table = quote(entity);
            return "SELECT " + table + "." + quote(column) + " FROM " + table + " WHERE " + where;
        }

        @Override
        public MutationExpression collectionMutation(String field, Mutation.Operation operation) {
            String encoded = ValueCodecs.toJson(operation.value());
            return switch (operation.kind()) {
                case APPEND_IF_ABSENT, APPEND ->
                    new MutationExpression(
                            "CASE WHEN EXISTS (SELECT 1 FROM json_each(COALESCE(" + field
                                    + ", '[]')) WHERE value IS json_extract(?, '$')) " + "THEN " + field
                                    + " ELSE json_insert(COALESCE(" + field
                                    + ", '[]'), '$[#]', json_extract(?, '$')) END",
                            List.of(encoded, encoded));
                case REMOVE ->
                    new MutationExpression(
                            "(SELECT COALESCE(json_group_array(value), '[]') FROM json_each(COALESCE(" + field
                                    + ", '[]')) WHERE value IS NOT json_extract(?, '$'))",
                            List.of(encoded));
                default -> null;
            };
        }

        @Override
        public boolean retryableWrite(SQLException failure) {
            return failure.getErrorCode() == 5 || failure.getErrorCode() == 6;
        }

        @Override
        public @NotNull String lockClause(@NotNull Query.LockMode mode) {
            // SQLite does not support FOR UPDATE / FOR SHARE; write locking is transaction-scoped.
            return "";
        }
    }
}
