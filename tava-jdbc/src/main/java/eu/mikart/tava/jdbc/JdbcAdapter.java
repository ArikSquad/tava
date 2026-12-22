package eu.mikart.tava.jdbc;

import eu.mikart.tava.TavaException;
import eu.mikart.tava.ValueCodecs;
import eu.mikart.tava.capability.Capabilities;
import eu.mikart.tava.data.ConflictDetail;
import eu.mikart.tava.data.EntityRecord;
import eu.mikart.tava.data.Identity;
import eu.mikart.tava.data.MutationResult;
import eu.mikart.tava.data.Page;
import eu.mikart.tava.query.Aggregation;
import eu.mikart.tava.query.Mutation;
import eu.mikart.tava.query.Predicate;
import eu.mikart.tava.query.Query;
import eu.mikart.tava.query.QueryDiagnostics;
import eu.mikart.tava.query.Sort;
import eu.mikart.tava.schema.CheckDefinition;
import eu.mikart.tava.schema.EntityDefinition;
import eu.mikart.tava.schema.FieldDefinition;
import eu.mikart.tava.schema.FieldType;
import eu.mikart.tava.schema.ForeignKeyDefinition;
import eu.mikart.tava.schema.GeneratedValue;
import eu.mikart.tava.schema.IndexDefinition;
import eu.mikart.tava.schema.LogicalType;
import eu.mikart.tava.schema.RecordSchemas;
import eu.mikart.tava.schema.ReferentialAction;
import eu.mikart.tava.schema.Schema;
import eu.mikart.tava.schema.SchemaRenames;
import eu.mikart.tava.schema.plan.ApplyOptions;
import eu.mikart.tava.schema.plan.ChangeRisk;
import eu.mikart.tava.schema.plan.SchemaChange;
import eu.mikart.tava.schema.plan.SchemaPlan;
import eu.mikart.tava.spi.Adapter;
import eu.mikart.tava.spi.EntityStore;
import eu.mikart.tava.spi.KeysetCursor;
import eu.mikart.tava.spi.KeysetPagination;
import eu.mikart.tava.spi.NativeAccess;
import eu.mikart.tava.spi.OperationContext;
import eu.mikart.tava.spi.SchemaManager;
import eu.mikart.tava.spi.TransactionManager;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.intellij.lang.annotations.RegExp;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** JDBC-backed implementation of the adapter SPI. */
public final class JdbcAdapter implements Adapter {
    private static final @RegExp String SAFE_NATIVE_TYPE_PATTERN = "[A-Za-z0-9_(), .]+";
    private static final @RegExp String SAFE_IDENTIFIER_TOKEN = "[A-Za-z0-9_.-]+";
    private static final Pattern DDL_PREFIX_PATTERN =
            Pattern.compile("^\\s*(?:CREATE|ALTER|DROP|TRUNCATE|RENAME)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SQLSERVER_NOW_DEFAULT_PATTERN =
            Pattern.compile("\\b(?:GETDATE|GETUTCDATE|SYSDATETIME|SYSUTCDATETIME|SYSDATETIMEOFFSET)\\s*\\(");

    private record TableMeta(
            List<String> primaryKeys, List<String> columns, Set<String> notNullColumns, Set<String> generatedColumns) {}

    /** Supplies connections for individual operations and transactions. */
    @FunctionalInterface
    public interface Connections {
        /**
         * Opens one connection for an adapter operation.
         *
         * @return connection that the adapter will close after use
         * @throws SQLException if the connection cannot be opened
         */
        @NotNull
        Connection open() throws SQLException;
    }

    private final JdbcProfile profile;
    private final Connections connections;
    private final Runnable closeAction;
    private final JdbcStore store = new JdbcStore();
    private final JdbcSchemas schemas = new JdbcSchemas();
    private final ConcurrentHashMap<String, TableMeta> tableCache = new ConcurrentHashMap<>();

    /**
     * Creates an adapter using a connection provider that remains externally managed.
     *
     * @param profile SQL dialect profile
     * @param connections connection provider
     */
    public JdbcAdapter(final @NotNull JdbcProfile profile, final @NotNull Connections connections) {
        this(profile, connections, () -> {});
    }

    /**
     * Creates an adapter using a connection provider and a provider cleanup action.
     *
     * @param profile SQL dialect profile
     * @param connections connection provider
     * @param closeAction cleanup action for externally managed connection resources
     */
    public JdbcAdapter(
            final @NotNull JdbcProfile profile,
            final @NotNull Connections connections,
            final @NotNull Runnable closeAction) {
        this.profile = Objects.requireNonNull(profile);
        Objects.requireNonNull(connections);
        this.connections = () -> JdbcOperations.guard(connections.open());
        this.closeAction = Objects.requireNonNull(closeAction);
    }

    /**
     * Creates an adapter that opens connections through {@link DriverManager}.
     *
     * @param profile SQL dialect profile
     * @param url JDBC connection URL
     * @param user optional database user
     * @param password optional database password
     * @return adapter that closes each connection after use
     */
    public static @NotNull JdbcAdapter driverManager(
            final @NotNull JdbcProfile profile,
            final @NotNull String url,
            final @Nullable String user,
            final @Nullable String password) {
        return new JdbcAdapter(
                profile,
                () -> user == null
                        ? DriverManager.getConnection(url)
                        : DriverManager.getConnection(url, user, password));
    }

    @Override
    public @NotNull String name() {
        return profile.name();
    }

    @Override
    public @NotNull Capabilities capabilities() {
        return profile.capabilities();
    }

    @Override
    public @NotNull SchemaManager schemas() {
        return schemas;
    }

    @Override
    public @NotNull EntityStore entities() {
        return store;
    }

    @Override
    public @NotNull TransactionManager transactions() {
        return new TransactionManager() {
            @Override
            public <R> R transaction(@NotNull Function<EntityStore, R> callback) {
                return inTransaction(callback::apply);
            }
        };
    }

    @Override
    public <R> R session(boolean readOnly, @NotNull Function<EntityStore, R> callback) {
        try (Connection connection = StatementCache.wrap(connections.open(), profile.statementCacheSize())) {
            boolean previousReadOnly = false;
            boolean changedReadOnly = false;
            if (readOnly) {
                try {
                    previousReadOnly = connection.isReadOnly();
                    if (!previousReadOnly) {
                        connection.setReadOnly(true);
                        changedReadOnly = true;
                    }
                } catch (SQLException ignored) {
                }
            }
            try {
                return callback.apply(new JdbcStore(connection, false));
            } finally {
                if (changedReadOnly) {
                    try {
                        connection.setReadOnly(previousReadOnly);
                    } catch (SQLException ignored) {
                    }
                }
            }
        } catch (SQLException failure) {
            throw data("Run session", failure);
        }
    }

    private <R> R inTransaction(Function<JdbcStore, R> callback) {
        try (Connection connection = StatementCache.wrap(connections.open(), profile.statementCacheSize())) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                R result = callback.apply(new JdbcStore(connection, true));
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException | Error failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollback) {
                    failure.addSuppressed(rollback);
                }
                throw failure;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        } catch (SQLException failure) {
            throw data("Run transaction", failure);
        }
    }

    @Override
    public @NotNull NativeAccess nativeAccess() {
        return nativeAccess(store);
    }

    private NativeAccess nativeAccess(JdbcStore store) {
        return new NativeAccess() {
            @Override
            @SuppressWarnings("deprecation")
            public <T> @NotNull T nativeHandle(final @NotNull Class<T> type) {
                if (store.pinned != null)
                    throw new TavaException.Capability(
                            "Use a native callback to access the pinned session or transaction connection");
                if (type != Connection.class) throw new IllegalArgumentException("JDBC adapter exposes Connection");
                try {
                    return type.cast(connections.open());
                } catch (SQLException failure) {
                    throw data("Open native connection", failure);
                }
            }

            @Override
            public <T, R> @Nullable R withNative(final @NotNull Class<T> type, final @NotNull Function<T, R> callback) {
                try (Lease lease = store.lease()) {
                    return callback.apply(type.cast(lease.connection));
                } catch (SQLException failure) {
                    throw data("Use native connection", failure);
                }
            }
        };
    }

    @Override
    public void close() {
        closeAction.run();
    }

    @FunctionalInterface
    private interface JdbcWrite<R> {
        R run() throws SQLException;
    }

    private final class JdbcStore implements EntityStore {
        private final Connection pinned;
        private final boolean inTransaction;

        JdbcStore() {
            this.pinned = null;
            this.inTransaction = false;
        }

        JdbcStore(Connection pinned, boolean inTransaction) {
            this.pinned = pinned;
            this.inTransaction = inTransaction;
        }

        private Lease lease() throws SQLException {
            return pinned == null ? new Lease(connections.open(), true) : new Lease(pinned, false);
        }

        @Override
        public NativeAccess nativeAccess() {
            return JdbcAdapter.this.nativeAccess(this);
        }

        @Override
        public @NotNull List<EntityRecord> insert(@NotNull String entity, @NotNull List<EntityRecord> records) {
            if (records.isEmpty()) return List.of();
            for (EntityRecord record : records) {
                if (record.values().isEmpty()) throw new IllegalArgumentException("record has no values");
            }
            try (Lease lease = lease()) {
                Connection connection = lease.connection;
                boolean owned = !inTransaction;
                boolean previousAutoCommit = connection.getAutoCommit();
                if (owned) connection.setAutoCommit(false);
                Savepoint savepoint = null;
                try {
                    if (!owned) {
                        if (previousAutoCommit)
                            throw new SQLException("Transaction connection must disable auto-commit for batch inserts");
                        savepoint = connection.setSavepoint();
                    }
                    List<EntityRecord> stored = new ArrayList<>();
                    TableMeta meta = tableMeta(connection, entity);
                    List<String> columns = meta.columns();
                    int start = 0;
                    while (start < records.size()) {
                        EntityRecord record = records.get(start);
                        if (!record.values().keySet().containsAll(columns)) {
                            stored.add(insertStored(connection, entity, record));
                            start++;
                            continue;
                        }
                        List<String> fields = records.get(start).values().keySet().stream()
                                .sorted()
                                .toList();
                        String sql = insertSql(entity, fields);
                        try (PreparedStatement statement = connection.prepareStatement(sql)) {
                            int end = start;
                            while (end < records.size()
                                    && end - start < OperationContext.options().jdbcBatchSize()
                                    && fields.equals(records.get(end).values().keySet().stream()
                                            .sorted()
                                            .toList())) {
                                bind(
                                        statement,
                                        fields.stream()
                                                .map(records.get(end)::get)
                                                .toList());
                                statement.addBatch();
                                stored.add(records.get(end));
                                end++;
                            }
                            for (int result : statement.executeBatch()) {
                                if (result == Statement.EXECUTE_FAILED) throw new SQLException("Batch insert failed");
                            }
                            start = end;
                        }
                    }
                    if (owned) connection.commit();
                    return List.copyOf(stored);
                } catch (SQLException | RuntimeException failure) {
                    if (owned)
                        try {
                            connection.rollback();
                        } catch (SQLException rollback) {
                            failure.addSuppressed(rollback);
                        }
                    else if (savepoint != null) {
                        try {
                            connection.rollback(savepoint);
                        } catch (SQLException rollback) {
                            rollback.addSuppressed(failure);
                            throw new TavaException.Transaction(
                                    "Rollback failed after batch insert into " + entity, rollback);
                        }
                    }
                    throw failure;
                } finally {
                    if (savepoint != null) {
                        try {
                            connection.releaseSavepoint(savepoint);
                        } catch (SQLException ignored) {
                        }
                    }
                    if (owned) connection.setAutoCommit(previousAutoCommit);
                }
            } catch (SQLException failure) {
                throw data("Batch insert into " + entity, failure);
            }
        }

        @Override
        public @NotNull List<MutationResult> insertIfAbsent(
                @NotNull String entity, @NotNull List<EntityRecord> records) {
            if (records.isEmpty()) return List.of();
            for (EntityRecord record : records) {
                if (record.values().isEmpty()) throw new IllegalArgumentException("record has no values");
            }
            List<String> sampleFields =
                    records.getFirst().values().keySet().stream().sorted().toList();
            if (profile.insertIfAbsentSql(entity, sampleFields) == null) {
                return records.stream()
                        .map(record -> insertResult(entity, record))
                        .toList();
            }
            try (Lease lease = lease()) {
                Connection connection = lease.connection;
                boolean owned = !inTransaction;
                boolean previousAutoCommit = connection.getAutoCommit();
                if (owned) connection.setAutoCommit(false);
                Savepoint savepoint = null;
                try {
                    if (!owned) {
                        if (previousAutoCommit)
                            throw new SQLException("Transaction connection must disable auto-commit for batch inserts");
                        savepoint = connection.setSavepoint();
                    }
                    List<MutationResult> results = new ArrayList<>(records.size());
                    int start = 0;
                    int batchLimit = OperationContext.options().jdbcBatchSize();
                    while (start < records.size()) {
                        List<String> fields = records.get(start).values().keySet().stream()
                                .sorted()
                                .toList();
                        String sql = profile.insertIfAbsentSql(entity, fields);
                        try (PreparedStatement statement = connection.prepareStatement(sql)) {
                            int end = start;
                            while (end < records.size()
                                    && end - start < batchLimit
                                    && fields.equals(records.get(end).values().keySet().stream()
                                            .sorted()
                                            .toList())) {
                                bind(
                                        statement,
                                        fields.stream()
                                                .map(records.get(end)::get)
                                                .toList());
                                statement.addBatch();
                                end++;
                            }
                            for (int count : statement.executeBatch()) {
                                if (count == Statement.EXECUTE_FAILED) {
                                    throw new SQLException("Batch insertIfAbsent failed");
                                }
                                if (count == Statement.SUCCESS_NO_INFO) {
                                    results.add(new MutationResult(-1, -1, 0, MutationResult.Outcome.INSERTED));
                                } else if (count == 0) {
                                    results.add(new MutationResult(0, 0, 1, MutationResult.Outcome.CONFLICT));
                                } else {
                                    results.add(MutationResult.changed(count, MutationResult.Outcome.INSERTED));
                                }
                            }
                            start = end;
                        }
                    }
                    if (owned) connection.commit();
                    return List.copyOf(results);
                } catch (SQLException | RuntimeException failure) {
                    if (owned) {
                        try {
                            connection.rollback();
                        } catch (SQLException rollback) {
                            failure.addSuppressed(rollback);
                        }
                    } else if (savepoint != null) {
                        try {
                            connection.rollback(savepoint);
                        } catch (SQLException rollback) {
                            rollback.addSuppressed(failure);
                            throw new TavaException.Transaction(
                                    "Rollback failed after batch insertIfAbsent into " + entity, rollback);
                        }
                    }
                    throw failure;
                } finally {
                    if (savepoint != null) {
                        try {
                            connection.releaseSavepoint(savepoint);
                        } catch (SQLException ignored) {
                        }
                    }
                    if (owned) connection.setAutoCommit(previousAutoCommit);
                }
            } catch (SQLException failure) {
                throw data("Batch insertIfAbsent into " + entity, failure);
            }
        }

        @Override
        public @NotNull EntityRecord insert(@NotNull String entity, @NotNull EntityRecord record) {
            if (record.values().isEmpty()) throw new IllegalArgumentException("record has no values");
            try (Lease lease = lease()) {
                return insertStored(lease.connection, entity, record);
            } catch (SQLException failure) {
                throw data("Insert into " + entity, failure);
            }
        }

        @Override
        public Object insertReturningKey(String entity, EntityRecord record, String keyColumn) {
            profile.quote(keyColumn);
            if (record.values().containsKey(keyColumn))
                throw new IllegalArgumentException("Omit the generated column from the insert: " + keyColumn);
            List<String> fields = new ArrayList<>(record.values().keySet());
            String sql = fields.isEmpty() ? profile.insertDefaultValues(entity, keyColumn) : insertSql(entity, fields);
            String action = "Insert into " + entity;
            if (!inTransaction) {
                if (pinned != null) {
                    try {
                        boolean previous = pinned.getAutoCommit();
                        pinned.setAutoCommit(false);
                        try {
                            Object key = insertGeneratedKey(
                                    pinned, entity, sql, record.values().values(), keyColumn);
                            pinned.commit();
                            return key;
                        } catch (SQLException | RuntimeException | Error failure) {
                            try {
                                pinned.rollback();
                            } catch (SQLException rollback) {
                                failure.addSuppressed(rollback);
                            }
                            throw failure;
                        } finally {
                            pinned.setAutoCommit(previous);
                        }
                    } catch (SQLException failure) {
                        throw data(action, failure);
                    }
                }
                return inTransaction(store -> {
                    try {
                        return store.insertGeneratedKey(
                                store.pinned, entity, sql, record.values().values(), keyColumn);
                    } catch (SQLException failure) {
                        throw data(action, failure);
                    }
                });
            }
            return withSavepoint(
                    action,
                    () -> insertGeneratedKey(
                            pinned, entity, sql, record.values().values(), keyColumn));
        }

        private Object insertGeneratedKey(
                Connection connection, String entity, String sql, Collection<?> values, String keyColumn)
                throws SQLException {
            String returning = profile.insertReturningKeySql(entity, sql, keyColumn);
            if (returning != null) {
                try (PreparedStatement statement = connection.prepareStatement(returning)) {
                    bind(statement, values);
                    try (ResultSet keys = statement.executeQuery()) {
                        if (!keys.next()) throw new SQLException("Insert did not return a generated key");
                        return requireKey(keys, keyColumn);
                    }
                }
            }
            // Oracle interpolates the requested column into its RETURNING clause verbatim.
            String generatedColumn = profile.name().equals("oracle") ? profile.quote(keyColumn) : keyColumn;
            try (PreparedStatement statement = connection.prepareStatement(sql, new String[] {generatedColumn})) {
                bind(statement, values);
                if (statement.executeUpdate() != 1) throw new SQLException("Expected one inserted row");
                try (ResultSet keys = statement.getGeneratedKeys()) {
                    if (!keys.next()) throw new SQLException("Database did not return a generated key");
                    return requireKey(keys, keyColumn);
                }
            }
        }

        @Override
        public Object upsertReturningKey(
                String entity, Identity key, EntityRecord insert, Mutation update, String returnColumn) {
            validateUpsertKey(key, insert, update);
            List<String> conflictKeys = List.copyOf(key.values().keySet());
            List<String> insertFields = List.copyOf(insert.values().keySet());
            List<Object> insertValues = insertFields.stream().map(insert::get).toList();
            JdbcProfile.StatementTemplate template = profile.upsertReturningSql(
                    entity, conflictKeys, insertFields, insertValues, update, null, List.of(), List.of(returnColumn));
            if (template != null) {
                return executeNative(() -> {
                    try (Lease lease = lease();
                            PreparedStatement statement = lease.connection.prepareStatement(template.sql())) {
                        bind(statement, template.parameters());
                        try (ResultSet result = statement.executeQuery()) {
                            if (!result.next()) throw new SQLException("Could not read the upserted row");
                            return requireKey(result, returnColumn);
                        }
                    } catch (SQLException failure) {
                        throw data("Upsert into " + entity, failure);
                    }
                });
            }
            if (!inTransaction) {
                return retryTransaction(store -> store.upsertReturningKey(entity, key, insert, update, returnColumn));
            }
            Predicate match = key.predicate();
            List<Object> parameters = new ArrayList<>();
            String lookup = profile.upsertKeyLookup(entity, returnColumn, predicateSql(match, parameters));
            return withSavepoint("Upsert into " + entity, () -> {
                if (update(entity, match, update) == 0) {
                    try {
                        withSavepoint("Insert into " + entity, () -> {
                            try (PreparedStatement statement = pinned.prepareStatement(insertSql(
                                    entity, List.copyOf(insert.values().keySet())))) {
                                bind(statement, insert.values().values());
                                if (statement.executeUpdate() != 1) throw new SQLException("Expected one inserted row");
                                return null;
                            }
                        });
                    } catch (TavaException.Conflict conflict) {
                        update(entity, match, update);
                        return lookupKey(lookup, parameters, returnColumn).orElseThrow(() -> conflict);
                    }
                }
                return lookupKey(lookup, parameters, returnColumn)
                        .orElseThrow(() -> new SQLException("Could not read the upserted row"));
            });
        }

        @Override
        public @NotNull Optional<EntityRecord> upsertReturning(
                @NotNull String entity,
                @NotNull Identity key,
                @NotNull EntityRecord insert,
                @NotNull Mutation update,
                @Nullable Predicate condition,
                @NotNull List<String> returnColumns) {
            if (returnColumns.isEmpty()) throw new IllegalArgumentException("returnColumns must not be empty");
            validateUpsertKey(key, insert, update);
            List<String> conflictKeys = List.copyOf(key.values().keySet());
            List<String> insertFields = List.copyOf(insert.values().keySet());
            List<Object> insertValues = insertFields.stream().map(insert::get).toList();
            List<Object> conditionParameters = new ArrayList<>();
            String conditionSql = null;
            if (condition != null && !(condition instanceof Predicate.All)) {
                conditionSql = predicateSql(condition, conditionParameters, profile.quote(entity) + ".");
            }
            JdbcProfile.StatementTemplate template = profile.upsertReturningSql(
                    entity,
                    conflictKeys,
                    insertFields,
                    insertValues,
                    update,
                    conditionSql,
                    conditionParameters,
                    returnColumns);
            if (template == null) {
                throw new TavaException.Capability(
                        profile.name() + " does not support single-statement upsertReturning");
            }
            return executeNative(() -> {
                try (Lease lease = lease();
                        PreparedStatement statement = lease.connection.prepareStatement(template.sql())) {
                    bind(statement, template.parameters());
                    try (ResultSet result = statement.executeQuery()) {
                        if (!result.next()) return Optional.empty();
                        ResultSetMetaData metadata = result.getMetaData();
                        return Optional.of(readRecord(result, metadata, metadata.getColumnCount()));
                    }
                } catch (SQLException failure) {
                    throw data("Upsert returning into " + entity, failure);
                }
            });
        }

        private Optional<Object> lookupKey(String sql, List<?> parameters, String column) throws SQLException {
            try (PreparedStatement statement = pinned.prepareStatement(sql)) {
                bind(statement, parameters);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) return Optional.empty();
                    return Optional.of(requireKey(result, column));
                }
            }
        }

        private <R> R withSavepoint(String action, JdbcWrite<R> operation) {
            try {
                Savepoint savepoint = pinned.setSavepoint();
                try {
                    return operation.run();
                } catch (SQLException | RuntimeException | Error failure) {
                    try {
                        pinned.rollback(savepoint);
                    } catch (SQLException rollback) {
                        failure.addSuppressed(rollback);
                        throw new TavaException.Transaction("Rollback failed after " + action, failure);
                    }
                    throw failure;
                } finally {
                    try {
                        pinned.releaseSavepoint(savepoint);
                    } catch (SQLException ignored) {
                    }
                }
            } catch (SQLException failure) {
                throw data(action, failure);
            }
        }

        @Override
        public @NotNull MutationResult insertResult(@NotNull String entity, @NotNull EntityRecord record) {
            if (record.values().isEmpty()) throw new IllegalArgumentException("record has no values");
            List<String> fields = new ArrayList<>(record.values().keySet());
            String sql = insertSql(entity, fields);
            try (Lease lease = lease()) {
                Connection connection = lease.connection;
                Savepoint savepoint = connection.getAutoCommit() ? null : connection.setSavepoint();
                try {
                    try (PreparedStatement ps = connection.prepareStatement(sql)) {
                        bind(ps, record.values().values());
                        ps.executeUpdate();
                    }
                    return MutationResult.changed(1, MutationResult.Outcome.INSERTED);
                } catch (SQLException failure) {
                    if (isConflict(failure)) {
                        if (savepoint != null) {
                            try {
                                connection.rollback(savepoint);
                            } catch (SQLException rollbackFailure) {
                                rollbackFailure.addSuppressed(failure);
                                throw data("Recover from insert conflict into " + entity, rollbackFailure);
                            }
                        }
                        return new MutationResult(
                                0, 0, 1, MutationResult.Outcome.CONFLICT, List.of(conflictDetail(failure)));
                    }
                    throw data("Insert into " + entity, failure);
                } finally {
                    if (savepoint != null) {
                        try {
                            connection.releaseSavepoint(savepoint);
                        } catch (SQLException ignored) {
                        }
                    }
                }
            } catch (SQLException failure) {
                throw data("Insert into " + entity, failure);
            }
        }

        @Override
        public @NotNull MutationResult updateResult(
                @NotNull String entity, @NotNull Predicate predicate, @NotNull Mutation mutation) {
            long changed = update(entity, predicate, mutation);
            return new MutationResult(
                    -1, changed, 0, changed == 0 ? MutationResult.Outcome.UNCHANGED : MutationResult.Outcome.UPDATED);
        }

        @Override
        public boolean exists(String entity, Predicate predicate) {
            List<Object> parameters = new ArrayList<>();
            String sql = "SELECT 1 FROM " + profile.quote(entity) + " WHERE " + predicateSql(predicate, parameters)
                    + " ORDER BY 1" + profile.pagination(1, 0);
            try (Lease lease = lease();
                    PreparedStatement statement = lease.connection.prepareStatement(sql)) {
                bind(statement, parameters);
                try (ResultSet result = statement.executeQuery()) {
                    return result.next();
                }
            } catch (SQLException failure) {
                throw data("Exists " + entity, failure);
            }
        }

        @Override
        public long count(String entity, Predicate predicate) {
            List<Object> parameters = new ArrayList<>();
            String sql =
                    "SELECT COUNT(*) FROM " + profile.quote(entity) + " WHERE " + predicateSql(predicate, parameters);
            try (Lease lease = lease();
                    PreparedStatement statement = lease.connection.prepareStatement(sql)) {
                bind(statement, parameters);
                try (ResultSet result = statement.executeQuery()) {
                    result.next();
                    return result.getLong(1);
                }
            } catch (SQLException failure) {
                throw data("Count " + entity, failure);
            }
        }

        @Override
        public QueryDiagnostics explain(String entity, Query query) {
            try (Lease lease = lease()) {
                return new QueryDiagnostics(
                        "jdbc-keyset",
                        KeysetPagination.ordering(
                                query.sorting(),
                                tableMeta(lease.connection, entity).primaryKeys()),
                        false,
                        "Parameterized SELECT; index selection and table scans are determined by the database optimizer");
            } catch (SQLException failure) {
                throw data("Explain " + entity, failure);
            }
        }

        @Override
        public List<EntityRecord> aggregate(String entity, Aggregation aggregation) {
            List<Object> parameters = new ArrayList<>();
            List<String> projections = new ArrayList<>(
                    aggregation.groupBy().size() + aggregation.metrics().size());
            List<String> groupCols =
                    aggregation.groupBy().stream().map(profile::quote).toList();
            projections.addAll(groupCols);
            for (Aggregation.Metric metric : aggregation.metrics()) {
                String expr = metricSql(metric, parameters);
                projections.add(expr + " AS " + profile.quote(metric.alias()));
            }
            StringBuilder sql = new StringBuilder("SELECT ")
                    .append(String.join(", ", projections))
                    .append(" FROM ")
                    .append(profile.quote(entity));
            appendWhere(sql, parameters, aggregation.predicate());
            if (!groupCols.isEmpty()) {
                sql.append(" GROUP BY ").append(String.join(", ", groupCols));
            }
            try (Lease lease = lease();
                    PreparedStatement statement = lease.connection.prepareStatement(sql.toString())) {
                bind(statement, parameters);
                try (ResultSet result = statement.executeQuery()) {
                    ResultSetMetaData metadata = result.getMetaData();
                    int columns = metadata.getColumnCount();
                    List<EntityRecord> rows = new ArrayList<>();
                    while (result.next()) rows.add(readRecord(result, metadata, columns));
                    return List.copyOf(rows);
                }
            } catch (SQLException failure) {
                throw data("Aggregate " + entity, failure);
            }
        }

        private String metricSql(Aggregation.Metric metric, List<Object> parameters) {
            if (metric.filter() == null || metric.filter() instanceof Predicate.All) {
                return switch (metric.operation()) {
                    case COUNT -> "COUNT(*)";
                    case SUM -> "SUM(" + profile.quote(metric.field()) + ")";
                    case AVG -> "AVG(" + profile.quote(metric.field()) + ")";
                    case MIN -> "MIN(" + profile.quote(metric.field()) + ")";
                    case MAX -> "MAX(" + profile.quote(metric.field()) + ")";
                };
            }
            String condition = predicateSql(metric.filter(), parameters);
            if (metric.operation() == Aggregation.Operation.COUNT) {
                return "COUNT(CASE WHEN " + condition + " THEN 1 END)";
            }
            String valueExpr = "CASE WHEN " + condition + " THEN " + profile.quote(metric.field()) + " END";
            return switch (metric.operation()) {
                case SUM -> "SUM(" + valueExpr + ")";
                case AVG -> "AVG(" + valueExpr + ")";
                case MIN -> "MIN(" + valueExpr + ")";
                case MAX -> "MAX(" + valueExpr + ")";
                default -> throw new IllegalStateException("Unexpected operation: " + metric.operation());
            };
        }

        @Override
        public List<EntityRecord> querySql(String sql, List<?> parameters) {
            try (Lease lease = lease();
                    PreparedStatement statement = lease.connection.prepareStatement(sql)) {
                bind(statement, parameters);
                try (ResultSet result = statement.executeQuery()) {
                    ResultSetMetaData metadata = result.getMetaData();
                    int columns = metadata.getColumnCount();
                    Set<String> labels = new HashSet<>();
                    for (int i = 1; i <= columns; i++) {
                        String label = metadata.getColumnLabel(i);
                        if (!labels.add(label))
                            throw new IllegalArgumentException("Duplicate SQL result label: " + label);
                    }
                    List<EntityRecord> rows = new ArrayList<>();
                    while (result.next()) rows.add(readRecord(result, metadata, columns));
                    return List.copyOf(rows);
                }
            } catch (SQLException failure) {
                throw data("Execute SQL query", failure);
            }
        }

        @Override
        public long executeSql(String sql, List<?> parameters) {
            try (Lease lease = lease();
                    PreparedStatement statement = lease.connection.prepareStatement(sql)) {
                bind(statement, parameters);
                int updated = statement.executeUpdate();
                if (DDL_PREFIX_PATTERN.matcher(sql).find()) {
                    tableCache.clear();
                }
                return updated;
            } catch (SQLException failure) {
                throw data("Execute SQL statement", failure);
            }
        }

        @Override
        public Optional<EntityRecord> findOne(String entity, Predicate predicate) {
            List<Object> parameters = new ArrayList<>();
            StringBuilder sql = new StringBuilder("SELECT * FROM ").append(profile.quote(entity));
            appendWhere(sql, parameters, predicate);
            sql.append(profile.defaultPaginationOrder()).append(profile.pagination(1, 0));
            try (Lease lease = lease();
                    PreparedStatement statement = lease.connection.prepareStatement(sql.toString())) {
                bind(statement, parameters);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) return Optional.empty();
                    ResultSetMetaData metadata = result.getMetaData();
                    return Optional.of(readRecord(result, metadata, metadata.getColumnCount()));
                }
            } catch (SQLException failure) {
                throw data("Query " + entity, failure);
            }
        }

        @Override
        public Optional<EntityRecord> findOne(
                String entity, Query query, @Nullable Class<? extends Record> sourceType) {
            List<Object> parameters = new ArrayList<>();
            String projection = query.projection().isEmpty()
                    ? profile.quote(entity) + ".*"
                    : query.projection().stream().map(profile::quote).collect(Collectors.joining(", "));
            StringBuilder sql = new StringBuilder("SELECT ")
                    .append(projection)
                    .append(" FROM ")
                    .append(profile.quote(entity));
            appendWhere(sql, parameters, query.predicate());
            if (query.sorting().isEmpty()) {
                sql.append(profile.defaultPaginationOrder());
            } else {
                Set<String> nonNull = nonNullColumnsHint(entity, sourceType);
                sql.append(" ORDER BY ")
                        .append(query.sorting().stream()
                                .map(sort -> profile.orderBy(
                                        profile.quote(sort.field()), sort.direction(), !nonNull.contains(sort.field())))
                                .collect(Collectors.joining(", ")));
            }
            sql.append(profile.pagination(1, query.offset()));
            try (Lease lease = lease();
                    PreparedStatement statement = lease.connection.prepareStatement(sql.toString())) {
                bind(statement, parameters);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) return Optional.empty();
                    ResultSetMetaData metadata = result.getMetaData();
                    return Optional.of(readRecord(result, metadata, metadata.getColumnCount()));
                }
            } catch (SQLException failure) {
                throw data("Query " + entity, failure);
            }
        }

        @Override
        public @NotNull Page<EntityRecord> find(@NotNull String entity, @NotNull Query query) {
            return find(entity, query, null);
        }

        @Override
        public Page<EntityRecord> find(String entity, Query query, @Nullable Class<? extends Record> sourceType) {
            try (Lease lease = lease()) {
                Connection connection = lease.connection;
                TableMeta meta = metadataFor(connection, entity, sourceType);
                List<String> keys = meta.primaryKeys();
                if (keys.isEmpty())
                    throw new TavaException.Capability("Pagination requires a primary key on " + entity);
                List<Sort> order = KeysetPagination.ordering(query.sorting(), keys);
                Predicate where = query.predicate();
                if (query.cursor() != null) {
                    List<Object> values =
                            KeysetCursor.decode(query.cursor(), profile.name() + ":" + entity, query, order);
                    where = Predicate.and(where, KeysetPagination.after(order, values, meta.notNullColumns()));
                }
                List<Object> parameters = new ArrayList<>();
                String projection = query.projection().isEmpty()
                        ? profile.quote(entity) + ".*"
                        : query.projection().stream().map(profile::quote).collect(Collectors.joining(", "));
                boolean includeCursorColumns = query.offset() == 0;
                StringBuilder sql = new StringBuilder("SELECT ").append(projection);
                if (includeCursorColumns) {
                    String aliasPrefix = "_tava_"
                            + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "_";
                    List<String> extraColumns = new ArrayList<>(order.size());
                    for (int i = 0; i < order.size(); i++) {
                        extraColumns.add(profile.quote(order.get(i).field()) + " AS " + profile.quote(aliasPrefix + i));
                    }
                    sql.append(", ").append(String.join(", ", extraColumns));
                }
                sql.append(" FROM ").append(profile.quote(entity)).append(profile.tableLockHint(query.lockMode()));
                appendWhere(sql, parameters, where);
                sql.append(" ORDER BY ");
                sql.append(order.stream()
                        .map(sort -> profile.orderBy(
                                profile.quote(sort.field()),
                                sort.direction(),
                                !meta.notNullColumns().contains(sort.field())))
                        .collect(Collectors.joining(", ")));
                int requested = query.limit() == 0 ? OperationContext.options().defaultPageSize() : query.limit();
                sql.append(profile.pagination(requested + 1, query.offset()));
                sql.append(profile.lockClause(query.lockMode()));
                try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
                    bind(statement, parameters);
                    try (ResultSet rs = statement.executeQuery()) {
                        ResultSetMetaData metadata = rs.getMetaData();
                        int visible = includeCursorColumns
                                ? metadata.getColumnCount() - order.size()
                                : metadata.getColumnCount();
                        List<EntityRecord> records = new ArrayList<>(Math.min(requested, 1023) + 1);
                        List<List<Object>> positions =
                                includeCursorColumns ? new ArrayList<>(Math.min(requested, 1023) + 1) : List.of();
                        while (rs.next()) {
                            records.add(readRecord(rs, metadata, visible));
                            if (includeCursorColumns) {
                                List<Object> position = new ArrayList<>(order.size());
                                for (int i = 1; i <= order.size(); i++)
                                    position.add(readValue(rs, metadata, visible + i));
                                positions.add(position);
                            }
                        }
                        boolean more = records.size() > requested;
                        if (more) records.removeLast();
                        String cursor = includeCursorColumns && more
                                ? KeysetCursor.encode(
                                        profile.name() + ":" + entity, query, order, positions.get(requested - 1))
                                : null;
                        return new Page<>(records, cursor);
                    }
                }
            } catch (SQLException failure) {
                throw data("Query " + entity, failure);
            }
        }

        @Override
        public @NotNull List<EntityRecord> findUnionAll(
                final @NotNull String entity, final @NotNull List<Query> queries) {
            if (queries.isEmpty()) return List.of();
            if (queries.size() == 1) return find(entity, queries.getFirst()).items();
            try (Lease lease = lease()) {
                Connection connection = lease.connection;
                List<Object> parameters = new ArrayList<>();
                String quotedTable = profile.quote(entity);
                StringBuilder sql = new StringBuilder();
                for (int i = 0; i < queries.size(); i++) {
                    if (i > 0) sql.append(" UNION ALL ");
                    Query query = queries.get(i);
                    String projection = query.projection().isEmpty()
                            ? quotedTable + ".*"
                            : query.projection().stream().map(profile::quote).collect(Collectors.joining(", "));
                    sql.append("(SELECT ")
                            .append(projection)
                            .append(" FROM ")
                            .append(quotedTable)
                            .append(profile.tableLockHint(query.lockMode()));
                    appendWhere(sql, parameters, query.predicate());
                    if (query.limit() > 0 || query.offset() > 0) {
                        int requested =
                                query.limit() == 0 ? OperationContext.options().defaultPageSize() : query.limit();
                        sql.append(profile.pagination(requested, query.offset()));
                    }
                    sql.append(profile.lockClause(query.lockMode())).append(')');
                }
                try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
                    bind(statement, parameters);
                    try (ResultSet rs = statement.executeQuery()) {
                        ResultSetMetaData metadata = rs.getMetaData();
                        int columns = metadata.getColumnCount();
                        List<EntityRecord> records = new ArrayList<>();
                        while (rs.next()) {
                            records.add(readRecord(rs, metadata, columns));
                        }
                        return List.copyOf(records);
                    }
                }
            } catch (SQLException failure) {
                throw data("UnionAll query " + entity, failure);
            }
        }

        @Override
        public long update(@NotNull String entity, @NotNull Predicate predicate, @NotNull Mutation mutation) {
            if (mutation.values().isEmpty() && mutation.operations().isEmpty()) return 0;
            List<Object> parameters = new ArrayList<>(mutation.values().values());
            String quotedTable = profile.quote(entity);
            StringBuilder sql = new StringBuilder("UPDATE ").append(quotedTable).append(" SET ");
            List<String> assignments = new ArrayList<>(
                    mutation.values().size() + mutation.operations().size());
            for (String field : mutation.values().keySet()) assignments.add(profile.quote(field) + " = ?");
            mutation.operations().forEach((field, operation) -> {
                String quoted = profile.quote(field);
                if (operation.kind() == Mutation.Kind.INCREMENT) {
                    assignments.add(quoted + " = " + quoted + " + ?");
                    parameters.add(operation.value());
                    return;
                }
                JdbcProfile.MutationExpression expression = profile.expressionMutation(quotedTable, quoted, operation);
                if (expression == null) expression = profile.collectionMutation(quoted, operation);
                if (expression == null)
                    throw new TavaException.Capability(
                            profile.name() + " does not support " + operation.kind() + " database-side mutations");
                assignments.add(quoted + " = " + expression.sql());
                parameters.addAll(expression.parameters());
            });
            sql.append(String.join(", ", assignments));
            appendWhere(sql, parameters, predicate);
            try (Lease lease = lease();
                    PreparedStatement ps = lease.connection.prepareStatement(sql.toString())) {
                bind(ps, parameters);
                return ps.executeUpdate();
            } catch (SQLException e) {
                throw data("Update " + entity, e);
            }
        }

        @Override
        public long delete(@NotNull String entity, @NotNull Predicate predicate) {
            List<Object> parameters = new ArrayList<>();
            StringBuilder sql = new StringBuilder("DELETE FROM ").append(profile.quote(entity));
            appendWhere(sql, parameters, predicate);
            try (Lease lease = lease();
                    PreparedStatement ps = lease.connection.prepareStatement(sql.toString())) {
                bind(ps, parameters);
                return ps.executeUpdate();
            } catch (SQLException e) {
                throw data("Delete from " + entity, e);
            }
        }

        @Override
        public @NotNull MutationResult upsert(
                @NotNull String entity,
                @NotNull Predicate identity,
                @NotNull EntityRecord insert,
                @NotNull Mutation update) {
            return upsert(entity, identity, insert, update, null);
        }

        @Override
        public @NotNull MutationResult upsert(
                @NotNull String entity,
                @NotNull Predicate identity,
                @NotNull EntityRecord insert,
                @NotNull Mutation update,
                @Nullable Predicate condition) {
            boolean hasCondition = condition != null && !(condition instanceof Predicate.All);
            JdbcProfile.StatementTemplate template =
                    buildNativeUpsertTemplate(entity, identity, insert, update, condition);
            if (template != null) {
                return executeNative(() -> {
                    try (Lease lease = lease();
                            PreparedStatement statement = lease.connection.prepareStatement(template.sql())) {
                        bind(statement, template.parameters());
                        int affected = statement.executeUpdate();
                        return mapUpsertCount(affected, template.distinguishesInsertVsUpdate(), update);
                    } catch (SQLException failure) {
                        throw data("Upsert into " + entity, failure);
                    }
                });
            }
            if (hasCondition) {
                throw new TavaException.Capability(
                        profile.name() + " does not support conditional single-statement upsert");
            }
            if (!inTransaction) {
                return retryTransaction(store -> store.upsert(entity, identity, insert, update, null));
            }
            long changed = update(entity, identity, update);
            if (changed > 0) return MutationResult.changed(changed, MutationResult.Outcome.UPDATED);
            Savepoint savepoint = null;
            try {
                try {
                    savepoint = pinned.setSavepoint();
                } catch (SQLException failure) {
                    throw data("Create upsert savepoint", failure);
                }
                insert(entity, insert);
                return MutationResult.changed(1, MutationResult.Outcome.INSERTED);
            } catch (TavaException.Conflict conflict) {
                try {
                    if (savepoint != null) pinned.rollback(savepoint);
                } catch (SQLException failure) {
                    conflict.addSuppressed(failure);
                    throw conflict;
                }
                changed = update(entity, identity, update);
                if (changed > 0)
                    return new MutationResult(
                            changed,
                            changed,
                            1,
                            MutationResult.Outcome.UPDATED,
                            conflict.getCause() instanceof SQLException sql ? List.of(conflictDetail(sql)) : List.of());
                if (!find(entity, Query.builder().where(identity).limit(1).build())
                        .items()
                        .isEmpty())
                    return new MutationResult(
                            1,
                            0,
                            1,
                            MutationResult.Outcome.UNCHANGED,
                            conflict.getCause() instanceof SQLException sql ? List.of(conflictDetail(sql)) : List.of());
                throw conflict;
            } finally {
                try {
                    if (savepoint != null) pinned.releaseSavepoint(savepoint);
                } catch (SQLException ignored) {
                }
            }
        }

        @Override
        public @NotNull List<MutationResult> upsert(
                @NotNull String entity,
                @NotNull List<Predicate> identities,
                @NotNull List<EntityRecord> inserts,
                @NotNull List<Mutation> updates) {
            if (identities.size() != inserts.size() || identities.size() != updates.size()) {
                throw new IllegalArgumentException("Bulk upsert lists must have the same size");
            }
            if (identities.isEmpty()) return List.of();
            List<JdbcProfile.StatementTemplate> templates = new ArrayList<>(identities.size());
            boolean allNative = true;
            for (int i = 0; i < identities.size(); i++) {
                JdbcProfile.StatementTemplate template =
                        buildNativeUpsertTemplate(entity, identities.get(i), inserts.get(i), updates.get(i), null);
                if (template == null) {
                    allNative = false;
                    break;
                }
                templates.add(template);
            }
            if (!allNative) {
                List<MutationResult> results = new ArrayList<>(identities.size());
                for (int i = 0; i < identities.size(); i++) {
                    results.add(upsert(entity, identities.get(i), inserts.get(i), updates.get(i)));
                }
                return List.copyOf(results);
            }
            try (Lease lease = lease()) {
                Connection connection = lease.connection;
                boolean owned = !inTransaction;
                boolean previousAutoCommit = connection.getAutoCommit();
                if (owned) connection.setAutoCommit(false);
                Savepoint savepoint = null;
                try {
                    if (!owned) {
                        if (previousAutoCommit)
                            throw new SQLException("Transaction connection must disable auto-commit for batch upserts");
                        savepoint = connection.setSavepoint();
                    }
                    List<MutationResult> results = new ArrayList<>(templates.size());
                    int batchLimit = OperationContext.options().jdbcBatchSize();
                    int start = 0;
                    while (start < templates.size()) {
                        JdbcProfile.StatementTemplate first = templates.get(start);
                        String sql = first.sql();
                        try (PreparedStatement statement = connection.prepareStatement(sql)) {
                            int end = start;
                            while (end < templates.size()
                                    && end - start < batchLimit
                                    && sql.equals(templates.get(end).sql())) {
                                bind(statement, templates.get(end).parameters());
                                statement.addBatch();
                                end++;
                            }
                            int[] counts = statement.executeBatch();
                            for (int i = 0; i < counts.length; i++) {
                                if (counts[i] == Statement.EXECUTE_FAILED) {
                                    throw new SQLException("Batch upsert failed");
                                }
                                results.add(mapUpsertCount(
                                        counts[i], first.distinguishesInsertVsUpdate(), updates.get(start + i)));
                            }
                            start = end;
                        }
                    }
                    if (owned) connection.commit();
                    return List.copyOf(results);
                } catch (SQLException | RuntimeException failure) {
                    if (owned) {
                        try {
                            connection.rollback();
                        } catch (SQLException rollback) {
                            failure.addSuppressed(rollback);
                        }
                    } else if (savepoint != null) {
                        try {
                            connection.rollback(savepoint);
                        } catch (SQLException rollback) {
                            rollback.addSuppressed(failure);
                            throw new TavaException.Transaction(
                                    "Rollback failed after batch upsert into " + entity, rollback);
                        }
                    }
                    throw failure;
                } finally {
                    if (savepoint != null) {
                        try {
                            connection.releaseSavepoint(savepoint);
                        } catch (SQLException ignored) {
                        }
                    }
                    if (owned) connection.setAutoCommit(previousAutoCommit);
                }
            } catch (SQLException failure) {
                throw data("Batch upsert into " + entity, failure);
            }
        }

        private <R> R executeNative(Supplier<R> action) {
            if (inTransaction || pinned != null) return action.get();
            for (int attempt = 1; ; attempt++) {
                try {
                    return action.get();
                } catch (RuntimeException failure) {
                    SQLException sql = sqlCause(failure);
                    if (attempt == 8
                            || sql == null
                            || !(profile.retryableWrite(sql) || "40001".equals(sql.getSQLState()))) {
                        throw failure;
                    }
                    LockSupport.parkNanos(attempt * 2_000_000L);
                }
            }
        }

        private @Nullable JdbcProfile.StatementTemplate buildNativeUpsertTemplate(
                String entity,
                Predicate identity,
                EntityRecord insert,
                Mutation update,
                @Nullable Predicate condition) {
            Map<String, Object> keyValues = extractEqualityColumns(identity);
            if (keyValues == null || keyValues.isEmpty()) return null;
            for (var entry : keyValues.entrySet()) {
                if (!insert.values().containsKey(entry.getKey())
                        || !Objects.deepEquals(entry.getValue(), insert.get(entry.getKey()))) {
                    return null;
                }
                if (update.values().containsKey(entry.getKey())
                        || update.operations().containsKey(entry.getKey())) {
                    return null;
                }
            }
            List<String> conflictKeys = List.copyOf(keyValues.keySet());
            List<String> insertFields = List.copyOf(insert.values().keySet());
            List<Object> insertValues = insertFields.stream().map(insert::get).toList();
            List<Object> conditionParams = new ArrayList<>();
            String conditionSql = null;
            if (condition != null && !(condition instanceof Predicate.All)) {
                conditionSql = predicateSql(condition, conditionParams, profile.quote(entity) + ".");
            }
            return profile.upsertSql(
                    entity, conflictKeys, insertFields, insertValues, update, conditionSql, conditionParams);
        }
    }

    private static MutationResult mapUpsertCount(int affected, boolean distinguishesInsertVsUpdate, Mutation update) {
        if (affected == Statement.SUCCESS_NO_INFO) {
            return new MutationResult(-1, -1, 0, MutationResult.Outcome.UPDATED);
        }
        if (distinguishesInsertVsUpdate) {
            if (affected == 1) return MutationResult.changed(1, MutationResult.Outcome.INSERTED);
            if (affected == 2) return MutationResult.changed(1, MutationResult.Outcome.UPDATED);
            return new MutationResult(1, 0, 0, MutationResult.Outcome.UNCHANGED);
        }
        if (affected == 0) return new MutationResult(1, 0, 0, MutationResult.Outcome.UNCHANGED);
        boolean noUpdate = update.values().isEmpty() && update.operations().isEmpty();
        return MutationResult.changed(
                affected, noUpdate ? MutationResult.Outcome.INSERTED : MutationResult.Outcome.UPDATED);
    }

    private static void validateUpsertKey(Identity key, EntityRecord insert, Mutation update) {
        key.values().forEach((field, value) -> {
            if (!Objects.deepEquals(value, insert.get(field)))
                throw new IllegalArgumentException("Insert must contain the matching key value for " + field);
            if (update.values().containsKey(field) || update.operations().containsKey(field))
                throw new IllegalArgumentException("Upsert cannot change the matching key column: " + field);
        });
    }

    private static @Nullable Map<String, Object> extractEqualityColumns(Predicate predicate) {
        Map<String, Object> columns = new LinkedHashMap<>();
        if (!collectEqualityColumns(predicate, columns)) return null;
        return columns;
    }

    private static boolean collectEqualityColumns(Predicate predicate, Map<String, Object> columns) {
        if (predicate instanceof Predicate.Comparison comparison) {
            if (comparison.operator() != Predicate.Operator.EQ || comparison.value() == null) return false;
            columns.put(comparison.field(), comparison.value());
            return true;
        }
        if (predicate instanceof Predicate.Junction junction && junction.and()) {
            for (Predicate child : junction.predicates()) {
                if (!collectEqualityColumns(child, columns)) return false;
            }
            return true;
        }
        return false;
    }

    private <R> R retryTransaction(Function<JdbcStore, R> operation) {
        for (int attempt = 1; ; attempt++) {
            try {
                return inTransaction(operation);
            } catch (RuntimeException failure) {
                SQLException sql = sqlCause(failure);
                if (attempt == 8 || sql == null || !(profile.retryableWrite(sql) || "40001".equals(sql.getSQLState())))
                    throw failure;
                LockSupport.parkNanos(attempt * 2_000_000L);
            }
        }
    }

    private static Object requireKey(ResultSet result, String column) throws SQLException {
        Object key = result.getObject(1);
        if (key == null) throw new SQLException("Database did not return a value for " + column);
        if (result.next()) throw new SQLException("Expected one value for " + column);
        return key;
    }

    private EntityRecord readRecord(ResultSet result, ResultSetMetaData metadata, int columns) throws SQLException {
        Map<String, Object> values = new LinkedHashMap<>(columns);
        for (int i = 1; i <= columns; i++) values.put(metadata.getColumnLabel(i), readValue(result, metadata, i));
        return EntityRecord.of(values);
    }

    private Object readValue(ResultSet result, ResultSetMetaData metadata, int index) throws SQLException {
        int type = metadata.getColumnType(index);
        String nativeType = metadata.getColumnTypeName(index).toUpperCase(Locale.ROOT);
        if (type == Types.TIMESTAMP_WITH_TIMEZONE
                || nativeType.contains("WITH TIME ZONE")
                || nativeType.equals("DATETIMEOFFSET")) return result.getObject(index, OffsetDateTime.class);
        if (type == Types.CLOB || type == Types.NCLOB || nativeType.equals("JSON") || nativeType.equals("JSONB"))
            return result.getString(index);
        if (type == Types.BLOB) return result.getBytes(index);
        Object value = result.getObject(index);
        if (profile.name().equals("oracle") && type == Types.TIMESTAMP && value != null)
            return result.getTimestamp(index);
        return value;
    }

    private TableMeta metadataFor(Connection connection, String entity, @Nullable Class<? extends Record> sourceType)
            throws SQLException {
        if (sourceType != null) {
            EntityDefinition def = RecordSchemas.describe(sourceType);
            List<String> keys = new ArrayList<>();
            List<String> cols = new ArrayList<>(def.fields().size());
            Set<String> nonNull = new HashSet<>();
            Set<String> generated = new HashSet<>();
            for (FieldDefinition field : def.fields()) {
                cols.add(field.name());
                if (field.identity()) keys.add(field.name());
                if (!field.nullable()) nonNull.add(field.name());
                if (field.generated() == GeneratedValue.IDENTITY
                        || field.generated() == GeneratedValue.NOW
                        || field.defaultExpression() != null) {
                    generated.add(field.name());
                }
            }
            if (!keys.isEmpty()) {
                return new TableMeta(List.copyOf(keys), List.copyOf(cols), Set.copyOf(nonNull), Set.copyOf(generated));
            }
        }
        return tableMeta(connection, entity);
    }

    private Set<String> nonNullColumnsHint(String entity, @Nullable Class<? extends Record> sourceType) {
        if (sourceType != null) {
            EntityDefinition def = RecordSchemas.describe(sourceType);
            Set<String> nonNull = new HashSet<>();
            for (FieldDefinition field : def.fields()) {
                if (!field.nullable()) nonNull.add(field.name());
            }
            return Set.copyOf(nonNull);
        }
        TableMeta cached = tableCache.get(entity);
        return cached == null ? Set.of() : cached.notNullColumns();
    }

    private TableMeta tableMeta(Connection connection, String entity) throws SQLException {
        TableMeta cached = tableCache.get(entity);
        if (cached != null) return cached;
        String namespace;
        try {
            namespace = connection.getSchema();
        } catch (SQLFeatureNotSupportedException unsupported) {
            namespace = null;
        }
        String catalog = connection.getCatalog();
        DatabaseMetaData meta = connection.getMetaData();
        SortedMap<Integer, String> keys = new TreeMap<>();
        try (ResultSet result = meta.getPrimaryKeys(catalog, namespace, entity)) {
            while (result.next()) keys.put(result.getInt("KEY_SEQ"), result.getString("COLUMN_NAME"));
        }
        List<String> primaryKeys = List.copyOf(keys.values());
        Set<String> keySet = new HashSet<>(primaryKeys);
        List<String> names = new ArrayList<>();
        Set<String> nonNull = new HashSet<>(primaryKeys);
        Set<String> generated = new HashSet<>();
        String escape = meta.getSearchStringEscape();
        String tablePattern = entity;
        if (escape != null && !escape.isEmpty()) {
            tablePattern = entity.replace(escape, escape + escape)
                    .replace("_", escape + "_")
                    .replace("%", escape + "%");
        }
        try (ResultSet result = meta.getColumns(catalog, namespace, tablePattern, "%")) {
            while (result.next()) {
                String name = result.getString("COLUMN_NAME");
                // Oracle exposes COLUMN_DEF as a LONG stream that must be read before higher column indices.
                String defaultValue = result.getString("COLUMN_DEF");
                String autoIncrement = result.getString("IS_AUTOINCREMENT");
                int nullable = result.getInt("NULLABLE");
                names.add(name);
                if (keySet.contains(name) || nullable == DatabaseMetaData.columnNoNulls) {
                    nonNull.add(name);
                }
                if ("YES".equals(autoIncrement) || defaultValue != null) {
                    generated.add(name);
                }
            }
        }
        TableMeta computed = new TableMeta(primaryKeys, List.copyOf(names), Set.copyOf(nonNull), Set.copyOf(generated));
        if (!names.isEmpty()) {
            tableCache.putIfAbsent(entity, computed);
        }
        return computed;
    }

    private EntityRecord insertStored(Connection connection, String entity, EntityRecord record) throws SQLException {
        List<String> fields = new ArrayList<>(record.values().keySet());
        TableMeta meta = tableMeta(connection, entity);
        List<String> keys = meta.primaryKeys();
        List<String> missingKeys =
                keys.stream().filter(key -> !record.values().containsKey(key)).toList();
        Map<String, Object> values = new LinkedHashMap<>(record.values());
        try (PreparedStatement statement = missingKeys.isEmpty()
                ? connection.prepareStatement(insertSql(entity, fields))
                : connection.prepareStatement(insertSql(entity, fields), missingKeys.toArray(String[]::new))) {
            bind(statement, record.values().values());
            statement.executeUpdate();
            if (!missingKeys.isEmpty()) {
                try (ResultSet generated = statement.getGeneratedKeys()) {
                    if (generated.next()) {
                        for (int i = 0; i < missingKeys.size(); i++)
                            values.put(missingKeys.get(i), generated.getObject(i + 1));
                    }
                }
            }
        }
        boolean needsLookup = !meta.generatedColumns().stream().allMatch(values::containsKey);
        if (needsLookup && !keys.isEmpty() && keys.stream().allMatch(key -> values.get(key) != null)) {
            String where = keys.stream().map(key -> profile.quote(key) + " = ?").collect(Collectors.joining(" AND "));
            try (PreparedStatement statement =
                    connection.prepareStatement("SELECT * FROM " + profile.quote(entity) + " WHERE " + where)) {
                bind(statement, keys.stream().map(values::get).toList());
                try (ResultSet result = statement.executeQuery()) {
                    if (result.next()) {
                        ResultSetMetaData metadata = result.getMetaData();
                        for (int i = 1; i <= metadata.getColumnCount(); i++) {
                            String field = metadata.getColumnLabel(i);
                            if (!record.values().containsKey(field)) values.put(field, readValue(result, metadata, i));
                        }
                    }
                }
            }
        }
        return EntityRecord.of(values);
    }

    private String insertSql(String entity, List<String> fields) {
        return "INSERT INTO " + profile.quote(entity) + " ("
                + fields.stream().map(profile::quote).collect(Collectors.joining(", ")) + ") VALUES ("
                + String.join(", ", Collections.nCopies(fields.size(), "?")) + ")";
    }

    private static final class Lease implements AutoCloseable {
        private final Connection connection;
        private final boolean owned;

        private Lease(Connection connection, boolean owned) {
            this.connection = connection;
            this.owned = owned;
        }

        @Override
        public void close() throws SQLException {
            if (owned) connection.close();
        }
    }

    private final class JdbcSchemas implements SchemaManager {
        @Override
        public @NotNull Schema inspect() {
            try (Connection c = connections.open()) {
                DatabaseMetaData meta = c.getMetaData();
                List<EntityDefinition> entities = new ArrayList<>();
                String schema;
                try {
                    schema = c.getSchema();
                } catch (SQLFeatureNotSupportedException unsupported) {
                    schema = null;
                }
                try (ResultSet tables = meta.getTables(c.getCatalog(), schema, "%", new String[] {"TABLE"})) {
                    while (tables.next()) {
                        String table = tables.getString("TABLE_NAME");
                        String catalog = tables.getString("TABLE_CAT");
                        String namespace = tables.getString("TABLE_SCHEM");
                        if (table.startsWith("SYSTEM_")) continue;
                        Set<String> identities = new HashSet<>();
                        try (ResultSet keys = meta.getPrimaryKeys(catalog, namespace, table)) {
                            while (keys.next()) identities.add(keys.getString("COLUMN_NAME"));
                        }
                        List<IndexDefinition> indexes = profile.indexes(c, catalog, namespace, table);
                        Set<String> uniqueFields = new HashSet<>();
                        for (IndexDefinition index : indexes) {
                            if (index.unique()
                                    && index.fields().size() == 1
                                    && index.expression(index.fields().getFirst()) == null) {
                                uniqueFields.add(index.fields().getFirst());
                            }
                        }
                        List<FieldDefinition> fields = new ArrayList<>();
                        String escape = meta.getSearchStringEscape();
                        String tablePattern = table.replace(escape, escape + escape)
                                .replace("_", escape + "_")
                                .replace("%", escape + "%");
                        try (ResultSet columns = meta.getColumns(catalog, namespace, tablePattern, "%")) {
                            while (columns.next()) {
                                String name = columns.getString("COLUMN_NAME");
                                String defaultValue = columns.getString("COLUMN_DEF");
                                GeneratedValue generated = "YES".equals(columns.getString("IS_AUTOINCREMENT"))
                                        ? GeneratedValue.IDENTITY
                                        : defaultValue != null && isNowDefault(defaultValue)
                                                ? GeneratedValue.NOW
                                                : GeneratedValue.NONE;
                                Map<String, Object> settings = new HashMap<>();
                                settings.put(profile.name() + ".type", columns.getString("TYPE_NAME"));
                                if (defaultValue != null) settings.put("jdbc.default", defaultValue);
                                settings.put("jdbc.size", columns.getInt("COLUMN_SIZE"));
                                settings.put("jdbc.scale", columns.getInt("DECIMAL_DIGITS"));
                                fields.add(new FieldDefinition(
                                        name,
                                        jdbcType(
                                                columns.getInt("DATA_TYPE"),
                                                columns.getInt("COLUMN_SIZE"),
                                                columns.getInt("DECIMAL_DIGITS")),
                                        !identities.contains(name)
                                                && columns.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls,
                                        identities.contains(name),
                                        uniqueFields.contains(name),
                                        generated,
                                        settings));
                            }
                        }
                        entities.add(new EntityDefinition(table, fields, indexes, Map.of()));
                    }
                }
                return new Schema(entities);
            } catch (SQLException e) {
                throw new TavaException.Schema("Inspect JDBC schema", e);
            }
        }

        @Override
        public @NotNull SchemaPlan plan(@NotNull Schema desired) {
            return plan(desired, SchemaRenames.none());
        }

        @Override
        public @NotNull SchemaPlan planExact(@NotNull Schema desired) {
            Schema actual = inspect();
            SchemaPlan additive = plan(desired);
            List<SchemaChange> changes = new ArrayList<>(additive.changes());
            List<String> dropIndexes = new ArrayList<>();
            List<String> dropFields = new ArrayList<>();
            List<String> dropEntities = new ArrayList<>();
            for (EntityDefinition current : actual.entities()) {
                EntityDefinition target = desired.entities().stream()
                        .filter(value -> value.name().equalsIgnoreCase(current.name()))
                        .findFirst()
                        .orElse(null);
                if (target == null) {
                    String statement = profile.dropEntity(current.name());
                    dropEntities.add(statement);
                    changes.add(new SchemaChange("Remove entity " + current.name(), ChangeRisk.DESTRUCTIVE, statement));
                    continue;
                }
                for (FieldDefinition field : current.fields()) {
                    FieldDefinition wanted = target.fields().stream()
                            .filter(value -> value.name().equalsIgnoreCase(field.name()))
                            .findFirst()
                            .orElse(null);
                    if (wanted == null) {
                        String statement = profile.dropField(current.name(), field.name());
                        dropFields.add(statement);
                        changes.add(new SchemaChange(
                                "Remove field " + current.name() + "." + field.name(),
                                ChangeRisk.DESTRUCTIVE,
                                statement));
                    } else if (field.unique() && !field.identity() && !wanted.unique()) {
                        changes.add(new SchemaChange(
                                "Remove uniqueness of " + current.name() + "." + field.name(),
                                ChangeRisk.UNSUPPORTED,
                                null));
                    }
                }
                for (IndexDefinition index : current.indexes()) {
                    boolean declared = target.indexes().stream()
                            .anyMatch(value -> value.name().equalsIgnoreCase(index.name()));
                    boolean identity = index.unique()
                            && index.fields().stream().allMatch(field -> index.expression(field) == null)
                            && new HashSet<>(index.fields())
                                    .equals(current.fields().stream()
                                            .filter(FieldDefinition::identity)
                                            .map(FieldDefinition::name)
                                            .collect(Collectors.toSet()));
                    boolean uniqueField = index.unique()
                            && index.fields().size() == 1
                            && index.expression(index.fields().getFirst()) == null
                            && target.fields().stream()
                                    .anyMatch(value -> value.name()
                                                    .equalsIgnoreCase(
                                                            index.fields().getFirst())
                                            && value.unique());
                    if (!declared && !identity && !uniqueField) {
                        String statement = profile.dropIndex(current.name(), index.name());
                        dropIndexes.add(statement);
                        changes.add(
                                new SchemaChange("Remove index " + index.name(), ChangeRisk.DESTRUCTIVE, statement));
                    }
                }
            }
            List<String> dropStatements = new ArrayList<>(dropIndexes.size() + dropFields.size() + dropEntities.size());
            dropStatements.addAll(dropIndexes);
            dropStatements.addAll(dropFields);
            dropStatements.addAll(dropEntities);
            return new SchemaPlan(changes, () -> {
                if (!actual.equals(inspect()))
                    throw new TavaException.Schema("Schema changed after planning; create a new plan");
                additive.apply(new ApplyOptions(true, true));
                execute(dropStatements);
            });
        }

        @Override
        public @NotNull SchemaPlan plan(@NotNull Schema desired, @NotNull SchemaRenames renames) {
            validate(desired);
            Schema actual = inspect();
            List<SchemaChange> changes = new ArrayList<>();
            List<String> statements = new ArrayList<>();
            Map<String, EntityDefinition> existing = new HashMap<>();
            Set<String> actualNames = actual.entities().stream()
                    .map(value -> value.name().toLowerCase(Locale.ROOT))
                    .collect(Collectors.toSet());
            for (EntityDefinition current : actual.entities()) {
                String finalName = renames.entities().getOrDefault(current.name(), current.name());
                if (!finalName.equals(current.name())) {
                    if (actualNames.contains(finalName.toLowerCase(Locale.ROOT)))
                        throw new TavaException.Schema(
                                "Cannot rename entity " + current.name() + " to existing entity " + finalName);
                    String statement = profile.renameEntity(current.name(), finalName);
                    statements.add(statement);
                    changes.add(new SchemaChange(
                            "Rename entity " + current.name() + " to " + finalName, ChangeRisk.SAFE, statement));
                }
                Map<String, String> fieldRenames = renames.fields().getOrDefault(finalName, Map.of());
                Set<String> currentFieldNames = current.fields().stream()
                        .map(value -> value.name().toLowerCase(Locale.ROOT))
                        .collect(Collectors.toSet());
                List<FieldDefinition> fields = new ArrayList<>();
                for (FieldDefinition field : current.fields()) {
                    String finalField = fieldRenames.getOrDefault(field.name(), field.name());
                    if (!finalField.equals(field.name())) {
                        if (currentFieldNames.contains(finalField.toLowerCase(Locale.ROOT)))
                            throw new TavaException.Schema("Cannot rename field " + finalName + "." + field.name()
                                    + " to existing field " + finalField);
                        String statement = profile.renameField(finalName, field.name(), finalField);
                        statements.add(statement);
                        changes.add(new SchemaChange(
                                "Rename field " + finalName + "." + field.name() + " to " + finalField,
                                ChangeRisk.SAFE,
                                statement));
                    }
                    fields.add(new FieldDefinition(
                            finalField,
                            field.type(),
                            field.nullable(),
                            field.identity(),
                            field.unique(),
                            field.generated(),
                            field.settings()));
                }
                existing.put(
                        finalName.toLowerCase(Locale.ROOT),
                        new EntityDefinition(
                                finalName,
                                fields,
                                current.indexes().stream()
                                        .map(index -> new IndexDefinition(
                                                index.name(),
                                                index.fields().stream()
                                                        .map(name -> index.expression(name) != null
                                                                ? name
                                                                : fieldRenames.getOrDefault(name, name))
                                                        .toList(),
                                                index.unique(),
                                                index.settings()))
                                        .toList(),
                                current.settings()));
            }
            for (EntityDefinition entity : desired.entities()) {
                EntityDefinition current = existing.get(entity.name().toLowerCase(Locale.ROOT));
                if (current == null) {
                    statements.add(createEntity(entity));
                    // Keep the generated SQL attached so callers can display or audit the plan.
                    changes.add(
                            new SchemaChange("Create entity " + entity.name(), ChangeRisk.SAFE, statements.getLast()));
                    for (IndexDefinition index : entity.indexes()) {
                        statements.add(createIndex(entity.name(), index));
                        changes.add(new SchemaChange(
                                "Create index " + index.name(), ChangeRisk.SAFE, statements.getLast()));
                    }
                } else {
                    Set<String> currentFields = new HashSet<>();
                    current.fields()
                            .forEach(field -> currentFields.add(field.name().toLowerCase(Locale.ROOT)));
                    for (FieldDefinition field : entity.fields()) {
                        FieldDefinition actualField = current.fields().stream()
                                .filter(value -> value.name().equalsIgnoreCase(field.name()))
                                .findFirst()
                                .orElse(null);
                        if (actualField != null) {
                            if (!compatibleType(field, actualField))
                                changes.add(new SchemaChange(
                                        "Change type of " + entity.name() + "." + field.name(),
                                        ChangeRisk.UNSUPPORTED,
                                        null));
                            if (actualField.identity() != field.identity())
                                changes.add(new SchemaChange(
                                        "Change identity of " + entity.name() + "." + field.name(),
                                        ChangeRisk.UNSUPPORTED,
                                        null));
                            if (field.unique() && !actualField.unique()) {
                                String statement = createIndex(
                                        entity.name(),
                                        new IndexDefinition(
                                                entity.name() + "_" + field.name() + "_unique",
                                                List.of(field.name()),
                                                true,
                                                Map.of()));
                                statements.add(statement);
                                changes.add(new SchemaChange(
                                        "Enforce uniqueness of " + entity.name() + "." + field.name(),
                                        ChangeRisk.SAFE,
                                        statement));
                            }
                            if (field.generated() != GeneratedValue.UUID
                                    && actualField.generated() != field.generated())
                                changes.add(new SchemaChange(
                                        "Change generation of " + entity.name() + "." + field.name(),
                                        ChangeRisk.UNSUPPORTED,
                                        null));
                        }
                        if (actualField != null && actualField.nullable() != field.nullable()) {
                            changes.add(new SchemaChange(
                                    "Change nullability of " + entity.name() + "." + field.name(),
                                    ChangeRisk.UNSUPPORTED,
                                    null));
                        }
                        if (!currentFields.contains(field.name().toLowerCase(Locale.ROOT))) {
                            String statement =
                                    "ALTER TABLE " + profile.quote(entity.name()) + " ADD " + fieldSql(entity, field);
                            statements.add(statement);
                            boolean hasDefault = field.generated() == GeneratedValue.NOW
                                    || (field.defaultExpression() != null
                                            && !field.defaultExpression().isBlank());
                            ChangeRisk risk = field.nullable() || hasDefault ? ChangeRisk.SAFE : ChangeRisk.UNSUPPORTED;
                            changes.add(new SchemaChange(
                                    "Add field " + entity.name() + "." + field.name(), risk, statement));
                        }
                    }
                    for (IndexDefinition index : entity.indexes()) {
                        IndexDefinition previous = current.indexes().stream()
                                .filter(value -> value.name().equalsIgnoreCase(index.name()))
                                .findFirst()
                                .orElse(null);
                        if (previous == null) {
                            String statement = createIndex(entity.name(), index);
                            statements.add(statement);
                            changes.add(new SchemaChange("Create index " + index.name(), ChangeRisk.SAFE, statement));
                        } else {
                            SchemaChange diff = compareIndexes(entity.name(), previous, index);
                            if (diff != null) {
                                changes.add(diff);
                                if (diff.nativeChange() instanceof List<?> replaceStatements) {
                                    for (Object stmt : replaceStatements) {
                                        if (stmt instanceof String sql) statements.add(sql);
                                    }
                                }
                            }
                        }
                    }
                }
            }
            return new SchemaPlan(changes, () -> {
                if (!actual.equals(inspect()))
                    throw new TavaException.Schema("Schema changed after planning; create a new plan");
                execute(statements);
            });
        }
    }

    private @Nullable SchemaChange compareIndexes(String entityName, IndexDefinition actual, IndexDefinition desired) {
        List<String> mismatches = new ArrayList<>();
        List<String> unverified = new ArrayList<>();

        Object indexUnverified = actual.settings().get(IndexExpressions.UNVERIFIED_INDEX_KEY);
        if (indexUnverified != null && !indexUnverified.toString().isBlank()) {
            unverified.add(indexUnverified + " could not be verified");
        }

        if (actual.unique() != desired.unique()) {
            mismatches.add("uniqueness (expected "
                    + (desired.unique() ? "unique" : "non-unique")
                    + ", found "
                    + (actual.unique() ? "unique" : "non-unique")
                    + ")");
        }

        List<String> actualFields = actual.fields();
        List<String> desiredFields = desired.fields();
        if (actualFields.size() != desiredFields.size()) {
            mismatches.add("key count (expected " + desiredFields.size() + ", found " + actualFields.size() + ")");
        }

        boolean supportsIndexCollation = !profile.indexCollationClause("BINARY").isEmpty();
        String defaultCollation = profile.defaultIndexCollation();

        int shared = Math.min(actualFields.size(), desiredFields.size());
        for (int i = 0; i < shared; i++) {
            int position = i + 1;
            String actualField = actualFields.get(i);
            String desiredField = desiredFields.get(i);

            Object keyUnverifiedObj = actual.settings().get(IndexExpressions.UNVERIFIED_PREFIX + actualField);
            Set<String> keyUnverified = keyUnverifiedObj == null
                    ? Set.of()
                    : Arrays.stream(keyUnverifiedObj.toString().split(","))
                            .map(String::trim)
                            .filter(s -> !s.isEmpty())
                            .collect(Collectors.toSet());

            if (keyUnverified.contains("expression")) {
                unverified.add("position " + position + " expression could not be verified");
            } else {
                String actualExpr = actual.expression(actualField);
                String desiredExpr = desired.expression(desiredField);
                if (desiredExpr != null && actualExpr != null) {
                    if (!IndexExpressions.normalize(desiredExpr).equals(IndexExpressions.normalize(actualExpr))) {
                        mismatches.add("position " + position + " expression (expected " + desiredExpr + ", found "
                                + actualExpr + ")");
                    }
                } else if (desiredExpr != null) {
                    mismatches.add("position " + position + " (expected expression " + desiredExpr + ", found column "
                            + actualField + ")");
                } else if (actualExpr != null) {
                    mismatches.add("position " + position + " (expected column " + desiredField + ", found expression "
                            + actualExpr + ")");
                } else if (!desiredField.equalsIgnoreCase(actualField)) {
                    mismatches.add("position " + position + " column (expected " + desiredField + ", found "
                            + actualField + ")");
                }
            }

            if (keyUnverified.contains("direction")) {
                unverified.add("position " + position + " direction could not be verified");
            } else {
                Sort.Direction actualDir = actual.direction(actualField);
                Sort.Direction desiredDir = desired.direction(desiredField);
                if (actualDir != desiredDir) {
                    mismatches.add("position " + position + " direction (expected " + desiredDir + ", found "
                            + actualDir + ")");
                }
            }

            if (keyUnverified.contains("collation")) {
                unverified.add("position " + position + " collation could not be verified");
            } else {
                String actualCollation = actual.collation(actualField);
                String desiredCollation = desired.collation(desiredField);
                if (desiredCollation != null && actualCollation == null) {
                    if (supportsIndexCollation) {
                        mismatches.add("position " + position + " collation (expected " + desiredCollation
                                + ", found default)");
                    } else {
                        unverified.add("position " + position + " collation could not be verified");
                    }
                } else if (desiredCollation != null && !desiredCollation.equalsIgnoreCase(actualCollation)) {
                    mismatches.add("position " + position + " collation (expected " + desiredCollation + ", found "
                            + actualCollation + ")");
                } else if (desiredCollation == null
                        && actualCollation != null
                        && (defaultCollation == null || !defaultCollation.equalsIgnoreCase(actualCollation))) {
                    mismatches.add(
                            "position " + position + " collation (expected default, found " + actualCollation + ")");
                }
            }
        }

        if (mismatches.isEmpty() && unverified.isEmpty()) return null;
        if (mismatches.isEmpty()) {
            return new SchemaChange(
                    "Cannot verify index " + desired.name() + ": " + String.join("; ", unverified),
                    ChangeRisk.UNSUPPORTED,
                    null);
        }
        List<String> details = new ArrayList<>(mismatches);
        details.addAll(unverified);
        if (unverified.isEmpty()) {
            List<String> replaceSql =
                    List.of(profile.dropIndex(entityName, desired.name()), createIndex(entityName, desired));
            return new SchemaChange(
                    "Replace index " + desired.name() + ": " + String.join("; ", details),
                    ChangeRisk.DESTRUCTIVE,
                    replaceSql);
        }
        return new SchemaChange(
                "Replace index " + desired.name() + ": " + String.join("; ", details), ChangeRisk.UNSUPPORTED, null);
    }

    private boolean compatibleType(FieldDefinition desired, FieldDefinition actual) {
        String expected = nativeType(desired);
        if (expected == null) expected = profile.type(desired);
        String found = Objects.toString(actual.settings().get(profile.name() + ".type"), "");
        String normalizedExpected = normalizeType(expected);
        String normalizedFound = normalizeType(found);
        boolean mysqlBoolean = (profile.name().equals("mysql") || profile.name().equals("mariadb"))
                && normalizedExpected.equals("BOOLEAN")
                && normalizedFound.equals("TINYINT")
                && actual.settings().get("jdbc.size") instanceof Number size
                && size.intValue() == 1;
        if (!normalizedExpected.equals(normalizedFound) && !mysqlBoolean) return false;
        Matcher dimensions = Pattern.compile("\\((\\d+)(?:\\s*,\\s*(\\d+))?\\)").matcher(expected);
        if (!profile.name().equals("sqlite") && dimensions.find()) {
            if (Integer.parseInt(dimensions.group(1))
                    != ((Number) actual.settings().get("jdbc.size")).intValue()) return false;
            if (dimensions.group(2) != null
                    && Integer.parseInt(dimensions.group(2))
                            != ((Number) actual.settings().get("jdbc.scale")).intValue()) return false;
        }
        if (desired.type().length() != null
                && !profile.name().equals("sqlite")
                && !desired.type().length().equals(actual.settings().get("jdbc.size"))) return false;
        if (desired.type().precision() != null && !profile.name().equals("sqlite")) {
            if (!desired.type().precision().equals(actual.settings().get("jdbc.size"))) return false;
            if (!Objects.equals(desired.type().scale(), actual.settings().get("jdbc.scale"))) return false;
        }
        return true;
    }

    private static String normalizeType(String type) {
        String normalized = type.toUpperCase(Locale.ROOT)
                .replaceAll("\\([^)]*\\)", "")
                .strip()
                .replaceAll("\\s+", " ");
        return switch (normalized) {
            case "CHARACTER VARYING", "VARCHAR2", "NVARCHAR", "NVARCHAR2" -> "VARCHAR";
            case "CHARACTER LARGE OBJECT", "CLOB", "LONGVARCHAR" -> "TEXT";
            case "INT", "INT4", "INT32" -> "INTEGER";
            case "INT8", "INT64" -> "BIGINT";
            case "FLOAT8", "DOUBLE" -> "DOUBLE PRECISION";
            case "BOOL", "BIT" -> "BOOLEAN";
            case "TIMESTAMPTZ", "DATETIMEOFFSET" -> "TIMESTAMP WITH TIME ZONE";
            case "DECIMAL" -> "NUMERIC";
            case "BINARY LARGE OBJECT" -> "BLOB";
            default -> normalized;
        };
    }

    private boolean isNowDefault(String defaultValue) {
        String normalized = defaultValue.toUpperCase(Locale.ROOT);
        if (normalized.contains("CURRENT_TIMESTAMP")) return true;
        return profile.name().equals("sqlserver")
                && SQLSERVER_NOW_DEFAULT_PATTERN.matcher(normalized).find();
    }

    private void validate(Schema schema) {
        for (EntityDefinition entity : schema.entities()) {
            for (FieldDefinition field : entity.fields()) {
                String nativeType = nativeType(field);
                if (nativeType != null
                        && (!nativeType.matches(SAFE_NATIVE_TYPE_PATTERN)
                                || nativeType.contains("--")
                                || nativeType.contains("/*"))) {
                    throw new TavaException.Schema(
                            "Unsafe native type override for " + entity.name() + "." + field.name());
                }
                validateToken(field.collation(), "collation", entity.name(), field.name());
                validateToken(field.charset(), "charset", entity.name(), field.name());
                validateSqlFragment(field.defaultExpression(), "default", entity.name(), field.name());
            }
            for (IndexDefinition index : entity.indexes()) {
                for (String field : index.fields()) {
                    validateToken(index.collation(field), "index collation", entity.name(), index.name());
                    validateSqlFragment(index.expression(field), "index expression", entity.name(), index.name());
                }
            }
            for (CheckDefinition check : entity.checks()) {
                validateSqlFragment(check.expression(), "check", entity.name(), check.name());
            }
            validateSqlFragment(profile.tableOptions(entity), "tableOptions", entity.name(), null);
        }
    }

    private static void validateToken(
            @Nullable String token, String kind, String entityName, @Nullable String fieldName) {
        if (token == null) return;
        if (!token.matches(SAFE_IDENTIFIER_TOKEN)) {
            throw new TavaException.Schema("Unsafe " + kind + " for " + entityName + "." + fieldName);
        }
    }

    private static void validateSqlFragment(
            @Nullable String fragment, String kind, String entityName, @Nullable String memberName) {
        if (fragment == null) return;
        if (fragment.indexOf(';') >= 0
                || fragment.indexOf('\0') >= 0
                || fragment.contains("--")
                || fragment.contains("/*")) {
            throw new TavaException.Schema(
                    "Unsafe " + kind + " for " + entityName + (memberName == null ? "" : "." + memberName));
        }
    }

    private String createEntity(EntityDefinition entity) {
        StringBuilder body = new StringBuilder(
                entity.fields().stream().map(field -> fieldSql(entity, field)).collect(Collectors.joining(", ")));
        boolean hasInlinePk = entity.fields().stream().anyMatch(field -> profile.inlinePrimaryKey(entity, field));
        if (!hasInlinePk) {
            List<String> identities = entity.fields().stream()
                    .filter(FieldDefinition::identity)
                    .map(field -> profile.quote(field.name()))
                    .toList();
            if (!identities.isEmpty())
                body.append(", PRIMARY KEY (")
                        .append(String.join(", ", identities))
                        .append(')');
        }
        for (CheckDefinition check : entity.checks()) {
            body.append(", ");
            if (check.name() != null)
                body.append("CONSTRAINT ").append(profile.quote(check.name())).append(' ');
            body.append("CHECK (").append(check.expression()).append(')');
        }
        for (ForeignKeyDefinition fk : entity.foreignKeys()) {
            body.append(", CONSTRAINT ")
                    .append(profile.quote(fk.name()))
                    .append(" FOREIGN KEY (")
                    .append(fk.fields().stream().map(profile::quote).collect(Collectors.joining(", ")))
                    .append(") REFERENCES ")
                    .append(profile.quote(fk.targetEntity()))
                    .append(" (")
                    .append(fk.targetFields().stream().map(profile::quote).collect(Collectors.joining(", ")))
                    .append(')');
            if (fk.onDelete() != ReferentialAction.NO_ACTION) {
                body.append(" ON DELETE ").append(fk.onDelete().sql());
            }
            if (fk.onUpdate() != ReferentialAction.NO_ACTION) {
                body.append(" ON UPDATE ").append(fk.onUpdate().sql());
            }
        }
        StringBuilder sql = new StringBuilder("CREATE TABLE ")
                .append(profile.supportsIfNotExists() ? "IF NOT EXISTS " : "")
                .append(profile.quote(entity.name()))
                .append(" (")
                .append(body)
                .append(')');
        String options = profile.tableOptions(entity);
        if (options != null && !options.isBlank()) {
            sql.append(' ').append(options);
        }
        return sql.toString();
    }

    private String fieldSql(EntityDefinition entity, FieldDefinition field) {
        String nativeType = nativeType(field);
        StringBuilder sql = new StringBuilder(profile.quote(field.name()))
                .append(' ')
                .append(nativeType == null ? profile.type(field) : nativeType);
        String charset = field.charset();
        if (charset != null && !charset.isBlank()) sql.append(profile.charsetClause(charset));
        String collation = field.collation();
        if (collation != null && !collation.isBlank()) sql.append(profile.collationClause(collation));
        String identity = profile.identityClause(field);
        if (!identity.isBlank()) sql.append(' ').append(identity);
        if (field.generated() == GeneratedValue.NOW) {
            sql.append(" DEFAULT CURRENT_TIMESTAMP");
        } else {
            String defaultExpr = field.defaultExpression();
            if (defaultExpr != null && !defaultExpr.isBlank())
                sql.append(" DEFAULT ").append(defaultExpr);
        }
        if (!field.nullable()) sql.append(" NOT NULL");
        if (field.unique()) sql.append(" UNIQUE");
        return sql.toString();
    }

    private String nativeType(FieldDefinition field) {
        Object value = field.settings().get(profile.name() + ".type");
        if (value == null && profile.name().equals("mariadb"))
            value = field.settings().get("mysql.type");
        return Objects.toString(value, null);
    }

    private String createIndex(String entity, IndexDefinition index) {
        String columns = index.fields().stream()
                .map(field -> {
                    String expression = index.expression(field);
                    String base = expression != null && !expression.isBlank()
                            ? (expression.trim().startsWith("(") ? expression.trim() : "(" + expression.trim() + ")")
                            : profile.quote(field);
                    StringBuilder part = new StringBuilder(base);
                    String collation = index.collation(field);
                    if (collation != null && !collation.isBlank()) {
                        part.append(profile.indexCollationClause(collation));
                    }
                    if (index.direction(field) == Sort.Direction.DESC) {
                        part.append(" DESC");
                    }
                    return part.toString();
                })
                .collect(Collectors.joining(", "));
        return "CREATE " + (index.unique() ? "UNIQUE " : "") + "INDEX " + profile.quote(index.name()) + " ON "
                + profile.quote(entity) + " (" + columns + ")";
    }

    private void execute(List<String> statements) {
        if (statements.isEmpty()) return;
        try (Connection c = connections.open();
                Statement statement = c.createStatement()) {
            boolean previous = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                for (String sql : statements) statement.execute(sql);
                c.commit();
            } catch (SQLException failure) {
                c.rollback();
                throw failure;
            } finally {
                c.setAutoCommit(previous);
            }
            tableCache.clear();
        } catch (SQLException e) {
            throw new TavaException.Schema("Apply JDBC schema plan", e);
        }
    }

    private void appendWhere(StringBuilder sql, List<Object> parameters, Predicate predicate) {
        if (predicate == null || predicate instanceof Predicate.All) return;
        sql.append(" WHERE ").append(predicateSql(predicate, parameters));
    }

    private String predicateSql(Predicate predicate, List<Object> parameters) {
        return predicateSql(predicate, parameters, "");
    }

    private String predicateSql(Predicate predicate, List<Object> parameters, String tablePrefix) {
        if (predicate instanceof Predicate.Not not) {
            return "NOT (" + predicateSql(not.predicate(), parameters, tablePrefix) + ")";
        }
        if (predicate instanceof Predicate.Comparison comparison) {
            String field = tablePrefix + profile.quote(comparison.field());
            if (comparison.operator() == Predicate.Operator.IS_NULL) return field + " IS NULL";
            if (comparison.operator() == Predicate.Operator.IS_NOT_NULL) return field + " IS NOT NULL";
            if (comparison.value() == null) {
                return switch (comparison.operator()) {
                    case EQ, EQ_IGNORE_CASE -> field + " IS NULL";
                    case NE -> field + " IS NOT NULL";
                    default ->
                        throw new TavaException.Capability(
                                "JDBC predicate " + comparison.operator() + " does not support null values");
                };
            }
            if (comparison.operator() == Predicate.Operator.IN) {
                if (!(comparison.value() instanceof Collection<?> values) || values.isEmpty())
                    throw new IllegalArgumentException("IN requires at least one value");
                parameters.addAll(values);
                return field + " IN (" + String.join(", ", Collections.nCopies(values.size(), "?")) + ")";
            }
            if (comparison.operator() == Predicate.Operator.CONTAINS
                    || comparison.operator() == Predicate.Operator.STARTS_WITH) {
                parameters.add(
                        comparison.operator() == Predicate.Operator.CONTAINS
                                ? "%" + comparison.value() + "%"
                                : comparison.value() + "%");
                return field + " LIKE ?";
            }
            if (comparison.operator() == Predicate.Operator.CONTAINS_IGNORE_CASE
                    || comparison.operator() == Predicate.Operator.STARTS_WITH_IGNORE_CASE) {
                parameters.add(
                        comparison.operator() == Predicate.Operator.CONTAINS_IGNORE_CASE
                                ? "%" + comparison.value() + "%"
                                : comparison.value() + "%");
                return profile.ignoreCaseLike(field);
            }
            if (comparison.operator() == Predicate.Operator.EQ_IGNORE_CASE) {
                parameters.add(comparison.value());
                return profile.ignoreCaseEquals(field);
            }
            parameters.add(comparison.value());
            String operator = switch (comparison.operator()) {
                case EQ -> "=";
                case NE -> "<>";
                case LT -> "<";
                case LTE -> "<=";
                case GT -> ">";
                case GTE -> ">=";
                default -> throw new TavaException.Capability("Unsupported JDBC predicate " + comparison.operator());
            };
            return field + " " + operator + " ?";
        }
        if (predicate instanceof Predicate.Junction junction) {
            return junction.predicates().stream()
                    .map(value -> "(" + predicateSql(value, parameters, tablePrefix) + ")")
                    .collect(Collectors.joining(junction.and() ? " AND " : " OR "));
        }
        return "1 = 1";
    }

    private static void bind(PreparedStatement statement, Collection<?> values) throws SQLException {
        int index = 1;
        for (Object value : values) {
            if (value instanceof Instant instant) statement.setTimestamp(index++, Timestamp.from(instant));
            else if (value instanceof Collection<?> || value instanceof Map<?, ?>)
                statement.setString(index++, ValueCodecs.toJson(value));
            else if (value instanceof Enum<?> enumeration) statement.setString(index++, enumeration.name());
            else statement.setObject(index++, value);
        }
    }

    private static FieldType jdbcType(int type, int size, int scale) {
        return switch (type) {
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER -> FieldType.of(LogicalType.INT32);
            case Types.BIGINT -> FieldType.of(LogicalType.INT64);
            case Types.FLOAT, Types.REAL, Types.DOUBLE -> FieldType.of(LogicalType.FLOAT64);
            case Types.NUMERIC, Types.DECIMAL -> FieldType.decimal(Math.max(size, 1), Math.max(scale, 0));
            case Types.BOOLEAN, Types.BIT -> FieldType.of(LogicalType.BOOLEAN);
            case Types.DATE -> FieldType.of(LogicalType.LOCAL_DATE);
            case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> FieldType.of(LogicalType.INSTANT);
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> FieldType.of(LogicalType.BINARY);
            case Types.CHAR, Types.VARCHAR, Types.NVARCHAR -> FieldType.string(Math.max(size, 1));
            default -> FieldType.of(LogicalType.TEXT);
        };
    }

    private TavaException data(String action, SQLException cause) {
        String message = action + " failed: " + cause.getMessage();
        String state = cause.getSQLState();
        if (isConflict(cause)) return new TavaException.Conflict(message, cause);
        if (state != null && state.startsWith("08")) return new TavaException.Connection(message, cause);
        return new TavaException.Data(message, cause);
    }

    private boolean isConflict(SQLException cause) {
        String state = cause.getSQLState();
        int code = cause.getErrorCode();
        if ("23505".equals(state) || code == 1062 || code == 2601 || code == 2627) return true;
        if (code == 1 && profile.name().equals("oracle")) return true;
        if (code != 19 || cause.getMessage() == null) return false;
        String message = cause.getMessage().toLowerCase(Locale.ROOT);
        return message.contains("unique constraint failed") || message.contains("primary key");
    }

    private static ConflictDetail conflictDetail(SQLException cause) {
        String state = cause.getSQLState();
        return new ConflictDetail(
                ConflictDetail.Kind.UNIQUE,
                null,
                state == null ? Integer.toString(cause.getErrorCode()) : state,
                cause.getMessage());
    }

    private static SQLException sqlCause(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            if (cause instanceof SQLException sql) return sql;
        return null;
    }
}
