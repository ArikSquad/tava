package eu.mikart.tava;

import eu.mikart.tava.capability.Capabilities;
import eu.mikart.tava.data.EntityRecord;
import eu.mikart.tava.data.Identity;
import eu.mikart.tava.data.MutationResult;
import eu.mikart.tava.data.Page;
import eu.mikart.tava.query.Aggregation;
import eu.mikart.tava.query.Mutation;
import eu.mikart.tava.query.Predicate;
import eu.mikart.tava.query.Query;
import eu.mikart.tava.query.QueryDiagnostics;
import eu.mikart.tava.schema.Schema;
import eu.mikart.tava.schema.SchemaRenames;
import eu.mikart.tava.schema.plan.ApplyOptions;
import eu.mikart.tava.schema.plan.SchemaPlan;
import eu.mikart.tava.spi.Adapter;
import eu.mikart.tava.spi.EntityStore;
import eu.mikart.tava.spi.ForwardingEntityStore;
import eu.mikart.tava.spi.NativeAccess;
import eu.mikart.tava.spi.OperationContext;
import eu.mikart.tava.spi.SchemaManager;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Main entry point for working with a Tava adapter.
 *
 * <p>A {@code Tava} instance owns the adapter passed to {@link #open(Adapter)} and closes it from {@link #close()}.
 * Create separate instances when you need independent adapter lifecycles.
 */
public final class Tava implements AutoCloseable {
    private static final Executor BLOCKING_EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
    private final Adapter adapter;
    private final Executor executor;
    private final TavaOptions options;
    private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock(true);
    private boolean closed;
    private final ThreadLocal<EntityStore> transactionStore = new ThreadLocal<>();
    private final EntityStore routedStore = new ForwardingEntityStore() {
        @Override
        protected EntityStore delegate() {
            return withLifecycle(Tava.this::currentStore);
        }

        @Override
        public Optional<Number> incrementReturning(
                String entity, Identity key, String field, Number amount, boolean create) {
            return withStore(
                    "incrementReturning",
                    entity,
                    1,
                    store -> store.incrementReturning(entity, key, field, amount, create));
        }

        @Override
        public List<EntityRecord> aggregate(String entity, Aggregation aggregation) {
            return withStore("aggregate", entity, 1, store -> store.aggregate(entity, aggregation));
        }

        @Override
        public Object insertReturningKey(String entity, EntityRecord record, String keyColumn) {
            return withStore(
                    "insertReturningKey", entity, 1, store -> store.insertReturningKey(entity, record, keyColumn));
        }

        @Override
        public Object upsertReturningKey(
                String entity, Identity key, EntityRecord insert, Mutation update, String returnColumn) {
            return withStore(
                    "upsertReturningKey",
                    entity,
                    1,
                    store -> store.upsertReturningKey(entity, key, insert, update, returnColumn));
        }

        @Override
        public List<EntityRecord> querySql(String sql, List<?> parameters) {
            return withStore("querySql", null, 1, store -> store.querySql(sql, parameters));
        }

        @Override
        public long executeSql(String sql, List<?> parameters) {
            return withStore("executeSql", null, 1, store -> store.executeSql(sql, parameters));
        }

        @Override
        public Optional<EntityRecord> findOne(String entity, Predicate predicate) {
            return withStore("find", entity, 1, store -> store.findOne(entity, predicate));
        }

        @Override
        public Optional<EntityRecord> findOne(String entity, Query query) {
            return withStore("find", entity, 1, store -> store.findOne(entity, query));
        }

        @Override
        public Optional<EntityRecord> findOne(
                String entity, Query query, @Nullable Class<? extends Record> sourceType) {
            return withStore("find", entity, 1, store -> store.findOne(entity, query, sourceType));
        }

        @Override
        public long count(String entity, Predicate predicate) {
            return withStore("count", entity, 1, store -> store.count(entity, predicate));
        }

        @Override
        public boolean exists(String entity, Predicate predicate) {
            return withStore("exists", entity, 1, store -> store.exists(entity, predicate));
        }

        @Override
        public QueryDiagnostics explain(String entity, Query query) {
            return withStore("explain", entity, 1, store -> store.explain(entity, configured(query)));
        }

        @Override
        public EntityRecord insert(String entity, EntityRecord record) {
            return withStore("insert", entity, 1, store -> store.insert(entity, record));
        }

        @Override
        public List<EntityRecord> insert(String entity, List<EntityRecord> records) {
            return withStore("insert", entity, records.size(), store -> store.insert(entity, records));
        }

        @Override
        public Page<EntityRecord> find(String entity, Query query) {
            return withStore("find", entity, 1, store -> store.find(entity, configured(query)));
        }

        @Override
        public Page<EntityRecord> find(String entity, Query query, Class<? extends Record> sourceType) {
            return withStore("find", entity, 1, store -> store.find(entity, configured(query), sourceType));
        }

        @Override
        public long update(String entity, Predicate predicate, Mutation mutation) {
            return withStore("update", entity, 1, store -> store.update(entity, predicate, mutation));
        }

        @Override
        public long delete(String entity, Predicate predicate) {
            return withStore("delete", entity, 1, store -> store.delete(entity, predicate));
        }

        @Override
        public MutationResult insertResult(String entity, EntityRecord record) {
            return withStore("insertResult", entity, 1, store -> store.insertResult(entity, record));
        }

        @Override
        public MutationResult updateResult(String entity, Predicate predicate, Mutation mutation) {
            return withStore("updateResult", entity, 1, store -> store.updateResult(entity, predicate, mutation));
        }

        @Override
        public MutationResult deleteResult(String entity, Predicate predicate) {
            return withStore("deleteResult", entity, 1, store -> store.deleteResult(entity, predicate));
        }

        @Override
        public MutationResult upsert(String entity, Predicate identity, EntityRecord insert, Mutation update) {
            return withStore("upsert", entity, 1, store -> store.upsert(entity, identity, insert, update));
        }

        @Override
        public MutationResult upsert(
                String entity,
                Predicate identity,
                EntityRecord insert,
                Mutation update,
                @Nullable Predicate condition) {
            return withStore("upsert", entity, 1, store -> store.upsert(entity, identity, insert, update, condition));
        }

        @Override
        public Optional<EntityRecord> upsertReturning(
                String entity,
                Identity key,
                EntityRecord insert,
                Mutation update,
                @Nullable Predicate condition,
                List<String> returnColumns) {
            return withStore(
                    "upsertReturning",
                    entity,
                    1,
                    store -> store.upsertReturning(entity, key, insert, update, condition, returnColumns));
        }

        @Override
        public List<MutationResult> insertIfAbsent(String entity, List<EntityRecord> records) {
            return withStore("insertIfAbsent", entity, records.size(), store -> store.insertIfAbsent(entity, records));
        }

        @Override
        public List<MutationResult> upsert(
                String entity, List<Predicate> identities, List<EntityRecord> inserts, List<Mutation> updates) {
            return withStore(
                    "upsert", entity, inserts.size(), store -> store.upsert(entity, identities, inserts, updates));
        }
    };
    private final SchemaManager routedSchema = new SchemaManager() {
        @Override
        public Schema inspect() {
            return withLifecycle(() -> adapter.schemas().inspect());
        }

        @Override
        public SchemaPlan plan(Schema desired) {
            return withLifecycle(() -> guardPlan(adapter.schemas().plan(desired)));
        }

        @Override
        public SchemaPlan planExact(Schema desired) {
            return withLifecycle(() -> guardPlan(adapter.schemas().planExact(desired)));
        }

        @Override
        public SchemaPlan plan(Schema desired, SchemaRenames renames) {
            return withLifecycle(() -> guardPlan(adapter.schemas().plan(desired, renames)));
        }
    };

    private Tava(final @NotNull Adapter adapter, final @NotNull Executor executor) {
        this(adapter, executor, TavaOptions.defaults());
    }

    private Tava(Adapter adapter, Executor executor, TavaOptions options) {
        this.options = Objects.requireNonNull(options);
        Semaphore permits = options.maxAsyncOperations() == 0 ? null : new Semaphore(options.maxAsyncOperations());
        this.adapter = Objects.requireNonNull(adapter);
        Objects.requireNonNull(executor);
        this.executor = command -> {
            if (transactionStore.get() != null
                    || adapter instanceof TransactionAdapter
                    || adapter instanceof SessionAdapter)
                throw new TavaException.Capability("Async operations are unavailable inside a transaction or session");
            if (permits != null && !permits.tryAcquire())
                throw new RejectedExecutionException("Tava async operation limit reached");
            try {
                executor.execute(() -> {
                    try {
                        command.run();
                    } finally {
                        if (permits != null) permits.release();
                    }
                });
            } catch (RuntimeException failure) {
                if (permits != null) permits.release();
                throw failure;
            }
        };
    }

    /**
     * Opens a Tava facade over the given adapter, using virtual threads for asynchronous blocking I/O.
     *
     * @param adapter adapter implementation to use for schema, data, and native access
     * @return a facade that delegates all operations to {@code adapter}
     */
    public static @NotNull Tava open(final @NotNull Adapter adapter) {
        return new Tava(adapter, BLOCKING_EXECUTOR);
    }

    /**
     * Opens a Tava facade with a caller-provided executor for asynchronous operations.
     *
     * @param adapter adapter implementation to use for schema, data, and native access
     * @param executor executor for asynchronous operations
     * @return a facade that delegates all operations to {@code adapter}
     */
    public static @NotNull Tava open(final @NotNull Adapter adapter, final @NotNull Executor executor) {
        return new Tava(adapter, executor);
    }

    /**
     * Opens a facade with operation controls and virtual-thread execution.
     *
     * @param adapter owned adapter
     * @param options operation controls
     * @return configured facade
     * @since 1.3.0
     */
    public static Tava open(Adapter adapter, TavaOptions options) {
        return new Tava(adapter, BLOCKING_EXECUTOR, options);
    }

    /**
     * Opens a facade with operation controls and a caller-owned executor.
     *
     * @param adapter owned adapter
     * @param executor caller-owned executor
     * @param options operation controls
     * @return configured facade
     * @since 1.3.0
     */
    public static Tava open(Adapter adapter, Executor executor, TavaOptions options) {
        return new Tava(adapter, executor, options);
    }

    /**
     * Returns the adapter name used in capability metadata.
     *
     * @return adapter name
     */
    public @NotNull String adapterName() {
        return withLifecycle(adapter::name);
    }

    /**
     * Returns the adapter's declared feature support and limits.
     *
     * @return adapter capabilities
     */
    public @NotNull Capabilities capabilities() {
        return withLifecycle(adapter::capabilities);
    }

    /**
     * Runs a parameterized SQL query, including joins and grouped aggregates on JDBC adapters. Use unique aliases for
     * result columns with overlapping names.
     *
     * @param sql SQL query with JDBC parameter markers
     * @param parameters values bound in marker order
     * @return query results
     */
    @Blocking
    public List<EntityRecord> querySql(String sql, List<?> parameters) {
        return routedStore.querySql(sql, parameters);
    }

    /**
     * Runs a parameterized SQL query and maps result column labels to a Java record.
     *
     * @param <P> projection record type
     * @param sql SQL query with JDBC parameter markers
     * @param parameters values bound in marker order
     * @param projection projection type
     * @return mapped query results
     */
    @Blocking
    public <P extends Record> List<P> querySql(String sql, List<?> parameters, Class<P> projection) {
        var mapper = RecordMapper.of(projection);
        return querySql(sql, parameters).stream().map(mapper::read).toList();
    }

    /**
     * Runs a parameterized SQL query asynchronously on the configured executor.
     *
     * @param sql SQL query with JDBC parameter markers
     * @param parameters values bound in marker order
     * @return future containing query results
     */
    public CompletableFuture<List<EntityRecord>> querySqlAsync(String sql, List<?> parameters) {
        return Async.submit(() -> querySql(sql, parameters), executor);
    }

    /**
     * Runs a parameterized SQL query asynchronously and maps result column labels to a Java record.
     *
     * @param <P> projection record type
     * @param sql SQL query with JDBC parameter markers
     * @param parameters values bound in marker order
     * @param projection projection type
     * @return future containing mapped query results
     */
    public <P extends Record> CompletableFuture<List<P>> querySqlAsync(
            String sql, List<?> parameters, Class<P> projection) {
        return Async.submit(() -> querySql(sql, parameters, projection), executor);
    }

    /**
     * Runs a parameterized SQL DML statement (insert, update, delete, merge) and returns the affected row count.
     *
     * @param sql SQL statement with JDBC parameter markers
     * @param parameters values bound in marker order
     * @return affected row count
     */
    @Blocking
    public long executeSql(String sql, List<?> parameters) {
        return routedStore.executeSql(sql, parameters);
    }

    /**
     * Runs a parameterized SQL DML statement asynchronously on the configured executor.
     *
     * @param sql SQL statement with JDBC parameter markers
     * @param parameters values bound in marker order
     * @return future containing affected row count
     */
    public CompletableFuture<Long> executeSqlAsync(String sql, List<?> parameters) {
        return Async.submit(() -> executeSql(sql, parameters), executor);
    }

    /**
     * Alias for {@link #executeSql(String, List)}.
     *
     * @param sql SQL statement with JDBC parameter markers
     * @param parameters values bound in marker order
     * @return affected row count
     */
    @Blocking
    public long updateSql(String sql, List<?> parameters) {
        return executeSql(sql, parameters);
    }

    /**
     * Alias for {@link #executeSqlAsync(String, List)}.
     *
     * @param sql SQL statement with JDBC parameter markers
     * @param parameters values bound in marker order
     * @return future containing affected row count
     */
    public CompletableFuture<Long> updateSqlAsync(String sql, List<?> parameters) {
        return executeSqlAsync(sql, parameters);
    }

    /**
     * Returns schema inspection and planning operations.
     *
     * @return schema manager
     */
    public @NotNull SchemaManager schema() {
        if (transactionStore.get() != null)
            throw new TavaException.Capability("Schema operations are unavailable inside a transaction");
        return routedSchema;
    }

    /**
     * Builds a schema plan by comparing the desired schema with the adapter's current schema. The returned plan is
     * inert until {@link SchemaPlan#apply()} is called.
     *
     * @param desired desired schema
     * @return an inert plan
     */
    public @NotNull SchemaPlan plan(final @NotNull Schema desired) {
        return schema().plan(desired);
    }

    /**
     * Builds a plan that also reports storage omitted from the desired schema.
     *
     * @param desired complete schema for the namespace
     * @return an inert plan that reports removals from the desired schema
     * @throws TavaException.Capability if exact reconciliation is unsupported by the adapter
     * @since 1.3.0
     */
    public @NotNull SchemaPlan planExact(final @NotNull Schema desired) {
        return schema().planExact(desired);
    }

    /**
     * Plans a schema while explicitly mapping existing entity and field names to desired names.
     *
     * @param desired desired schema
     * @param renames explicit entity and field rename mappings
     * @return an inert plan
     */
    public @NotNull SchemaPlan plan(final @NotNull Schema desired, final @NotNull SchemaRenames renames) {
        return schema().plan(desired, renames);
    }

    /**
     * Returns a typed record facade for the entity inferred from the record annotations. Use {@link #records(String)}
     * when you need partial projections or dynamic field sets.
     *
     * @param <T> record type
     * @param type annotated record class
     * @return typed entity facade
     */
    public <T extends Record> @NotNull EntityHandle<T> entityHandle(final @NotNull Class<T> type) {
        final RecordMapper<T> mapper = RecordMapper.of(type);
        return new EntityHandle<>(mapper.entityName(), routedStore, mapper, executor);
    }

    /**
     * Returns a typed record facade for an explicit entity name. Use {@link #records(String)} when you need partial
     * projections or dynamic field sets.
     *
     * @param <T> record type
     * @param name entity name
     * @param type record class
     * @return typed entity facade
     */
    public <T extends Record> @NotNull EntityHandle<T> entityHandle(
            final @NotNull String name, final @NotNull Class<T> type) {
        return new EntityHandle<>(name, routedStore, RecordMapper.of(type), executor);
    }

    /**
     * Returns the legacy typed record facade.
     *
     * @param <T> record type
     * @param type record class
     * @return typed entity facade
     * @deprecated Use {@link #entityHandle(Class)}.
     */
    @Deprecated(forRemoval = true)
    @SuppressWarnings("removal")
    public <T extends Record> @NotNull Entity<T> entity(final @NotNull Class<T> type) {
        final RecordMapper<T> mapper = RecordMapper.of(type);
        return new Entity<>(mapper.entityName(), routedStore, mapper, executor);
    }

    /**
     * Returns the legacy typed record facade.
     *
     * @param <T> record type
     * @param name entity name
     * @param type record class
     * @return typed entity facade
     * @deprecated Use {@link #entityHandle(String, Class)}.
     */
    @Deprecated(forRemoval = true)
    @SuppressWarnings("removal")
    public <T extends Record> @NotNull Entity<T> entity(final @NotNull String name, final @NotNull Class<T> type) {
        return new Entity<>(name, routedStore, RecordMapper.of(type), executor);
    }

    /**
     * Returns an untyped record facade for dynamic records, partial projections, and schema-free workflows.
     *
     * @param entity name of the entity
     * @return dynamic record facade
     */
    public @NotNull Records records(final @NotNull String entity) {
        return new Records(entity, routedStore, executor);
    }

    /**
     * Runs the callback in one adapter transaction. Transaction-scoped facades are valid only on the callback thread
     * and until the callback returns.
     *
     * @param callback transaction work
     * @param <R> result type
     * @return the callback result after the transaction completes
     */
    @Blocking
    public <R> R transaction(final @NotNull Function<Tava, R> callback) {
        Objects.requireNonNull(callback, "callback");
        if (transactionStore.get() != null
                || adapter instanceof TransactionAdapter
                || adapter instanceof SessionAdapter)
            throw new TavaException.Capability("Nested transactions or sessions are unsupported");
        Lock activeTransaction = lifecycle.readLock();
        activeTransaction.lock();
        try {
            if (closed) throw new IllegalStateException("Tava is closed");
            return adapter.transactions().transaction(store -> {
                var scoped = new ScopedStore(store, false);
                transactionStore.set(scoped);
                try {
                    return callback.apply(new Tava(new TransactionAdapter(adapter, scoped), executor, options));
                } finally {
                    scoped.active = false;
                    transactionStore.remove();
                }
            });
        } finally {
            activeTransaction.unlock();
        }
    }

    /**
     * Runs the entire transaction callback on the configured executor. Cancellation interrupts the worker. The callback
     * must perform its operations synchronously using the supplied facade.
     *
     * @param callback transaction work
     * @param <R> result type
     * @return future containing the result after the transaction completes
     * @since 1.3.1
     */
    public <R> CompletableFuture<R> transactionAsync(Function<Tava, R> callback) {
        Objects.requireNonNull(callback, "callback");
        return Async.submit(() -> transaction(callback), executor);
    }

    /**
     * Runs the callback with a pinned adapter connection/session without starting a write transaction.
     *
     * @param <R> result type
     * @param callback session work
     * @return callback result
     */
    @Blocking
    public <R> R session(final @NotNull Function<Tava, R> callback) {
        return runSession(false, callback);
    }

    /**
     * Runs a connection-reusing session asynchronously on the configured executor.
     *
     * @param <R> result type
     * @param callback session work
     * @return future containing the callback result
     */
    public <R> CompletableFuture<R> sessionAsync(final @NotNull Function<Tava, R> callback) {
        Objects.requireNonNull(callback, "callback");
        return Async.submit(() -> session(callback), executor);
    }

    /**
     * Runs a read-only connection-reusing session without starting a write transaction. Write operations inside the
     * callback are rejected with {@link TavaException.Capability}.
     *
     * @param <R> result type
     * @param callback read-only session work
     * @return callback result
     */
    @Blocking
    public <R> R readOnly(final @NotNull Function<Tava, R> callback) {
        return runSession(true, callback);
    }

    /**
     * Runs a read-only session asynchronously on the configured executor.
     *
     * @param <R> result type
     * @param callback read-only session work
     * @return future containing the callback result
     */
    public <R> CompletableFuture<R> readOnlyAsync(final @NotNull Function<Tava, R> callback) {
        Objects.requireNonNull(callback, "callback");
        return Async.submit(() -> readOnly(callback), executor);
    }

    private <R> R runSession(boolean readOnly, Function<Tava, R> callback) {
        Objects.requireNonNull(callback, "callback");
        if (transactionStore.get() != null
                || adapter instanceof TransactionAdapter
                || adapter instanceof SessionAdapter)
            throw new TavaException.Capability("Nested transactions or sessions are unsupported");
        Lock activeSession = lifecycle.readLock();
        activeSession.lock();
        try {
            if (closed) throw new IllegalStateException("Tava is closed");
            return adapter.session(readOnly, store -> {
                var scoped = new ScopedStore(store, readOnly);
                transactionStore.set(scoped);
                try {
                    return callback.apply(new Tava(new SessionAdapter(adapter, scoped, readOnly), executor, options));
                } finally {
                    scoped.active = false;
                    transactionStore.remove();
                }
            });
        } finally {
            activeSession.unlock();
        }
    }

    private static final class ScopedStore extends ForwardingEntityStore {
        private final EntityStore store;
        private final boolean readOnly;
        private final Thread owner = Thread.currentThread();
        private volatile boolean active = true;

        ScopedStore(EntityStore store, boolean readOnly) {
            this.store = store;
            this.readOnly = readOnly;
        }

        private void requireWritable() {
            if (readOnly) throw new TavaException.Capability("Write operations are not allowed in a read-only session");
        }

        @Override
        public Optional<EntityRecord> findOne(String entity, Predicate predicate) {
            return delegate().findOne(entity, predicate);
        }

        @Override
        public Optional<EntityRecord> findOne(String entity, Query query) {
            return delegate().findOne(entity, query);
        }

        @Override
        public Optional<EntityRecord> findOne(
                String entity, Query query, @Nullable Class<? extends Record> sourceType) {
            return delegate().findOne(entity, query, sourceType);
        }

        @Override
        public EntityRecord insert(String entity, EntityRecord record) {
            requireWritable();
            return super.insert(entity, record);
        }

        @Override
        public List<EntityRecord> insert(String entity, List<EntityRecord> records) {
            requireWritable();
            return super.insert(entity, records);
        }

        @Override
        public Object insertReturningKey(String entity, EntityRecord record, String keyColumn) {
            requireWritable();
            return super.insertReturningKey(entity, record, keyColumn);
        }

        @Override
        public Object upsertReturningKey(
                String entity, Identity key, EntityRecord insert, Mutation update, String returnColumn) {
            requireWritable();
            return super.upsertReturningKey(entity, key, insert, update, returnColumn);
        }

        @Override
        public Optional<Number> incrementReturning(
                String entity, Identity key, String field, Number amount, boolean create) {
            requireWritable();
            return super.incrementReturning(entity, key, field, amount, create);
        }

        @Override
        public long update(String entity, Predicate predicate, Mutation mutation) {
            requireWritable();
            return super.update(entity, predicate, mutation);
        }

        @Override
        public long delete(String entity, Predicate predicate) {
            requireWritable();
            return super.delete(entity, predicate);
        }

        @Override
        public MutationResult insertResult(String entity, EntityRecord record) {
            requireWritable();
            return super.insertResult(entity, record);
        }

        @Override
        public MutationResult updateResult(String entity, Predicate predicate, Mutation mutation) {
            requireWritable();
            return super.updateResult(entity, predicate, mutation);
        }

        @Override
        public MutationResult deleteResult(String entity, Predicate predicate) {
            requireWritable();
            return super.deleteResult(entity, predicate);
        }

        @Override
        public MutationResult upsert(String entity, Predicate identity, EntityRecord insert, Mutation update) {
            requireWritable();
            return super.upsert(entity, identity, insert, update);
        }

        @Override
        public MutationResult upsert(
                String entity,
                Predicate identity,
                EntityRecord insert,
                Mutation update,
                @Nullable Predicate condition) {
            requireWritable();
            return super.upsert(entity, identity, insert, update, condition);
        }

        @Override
        public Optional<EntityRecord> upsertReturning(
                String entity,
                Identity key,
                EntityRecord insert,
                Mutation update,
                @Nullable Predicate condition,
                List<String> returnColumns) {
            requireWritable();
            return super.upsertReturning(entity, key, insert, update, condition, returnColumns);
        }

        @Override
        public List<MutationResult> insertIfAbsent(String entity, List<EntityRecord> records) {
            requireWritable();
            return super.insertIfAbsent(entity, records);
        }

        @Override
        public List<MutationResult> upsert(
                String entity, List<Predicate> identities, List<EntityRecord> inserts, List<Mutation> updates) {
            requireWritable();
            return super.upsert(entity, identities, inserts, updates);
        }

        @Override
        public long executeSql(String sql, List<?> parameters) {
            requireWritable();
            return super.executeSql(sql, parameters);
        }

        @Override
        protected EntityStore delegate() {
            if (!active || Thread.currentThread() != owner)
                throw new IllegalStateException("Scoped handle is no longer active on its owning thread");
            return store;
        }
    }

    private EntityStore currentStore() {
        EntityStore current = transactionStore.get();
        return current == null ? adapter.entities() : current;
    }

    private Query configured(Query query) {
        int limit = query.limit() == 0 ? options.defaultPageSize() : query.limit();
        if (limit > options.maxPageSize()) throw new IllegalArgumentException("Query exceeds maximum page size");
        return new Query(query.predicate(), query.projection(), query.sorting(), limit, query.cursor(), query.offset());
    }

    private <R> R withStore(String operation, String entity, int batchSize, Function<EntityStore, R> action) {
        return withLifecycle(() -> {
            long started = System.nanoTime();
            boolean successful = false;
            try (OperationContext context = OperationContext.open(options)) {
                try {
                    context.check();
                    R result = action.apply(currentStore());
                    context.check();
                    successful = true;
                    return result;
                } finally {
                    try {
                        options.listener()
                                .accept(new OperationEvent(
                                        adapter.name(),
                                        entity,
                                        operation,
                                        Duration.ofNanos(System.nanoTime() - started),
                                        batchSize,
                                        successful,
                                        context.metrics()));
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        });
    }

    private <R> R withLifecycle(Supplier<R> operation) {
        Lock activeOperation = lifecycle.readLock();
        activeOperation.lock();
        try (OperationContext context = OperationContext.open(options)) {
            if (closed) throw new IllegalStateException("Tava is closed");
            context.check();
            R result = operation.get();
            context.check();
            return result;
        } finally {
            activeOperation.unlock();
        }
    }

    private SchemaPlan guardPlan(SchemaPlan plan) {
        return new SchemaPlan(
                plan.changes(),
                () -> withLifecycle(() -> {
                    plan.apply(new ApplyOptions(true, true));
                    return null;
                }));
    }

    private record TransactionAdapter(Adapter delegate, ScopedStore store) implements Adapter {
        public String name() {
            return delegate.name();
        }

        public Capabilities capabilities() {
            return delegate.capabilities();
        }

        public SchemaManager schemas() {
            throw new TavaException.Capability("Schema operations are unavailable inside a transaction");
        }

        public EntityStore entities() {
            return store;
        }

        public NativeAccess nativeAccess() {
            return store.nativeAccess();
        }

        public void close() {}
    }

    private record SessionAdapter(Adapter delegate, ScopedStore store, boolean readOnly) implements Adapter {
        public String name() {
            return delegate.name();
        }

        public Capabilities capabilities() {
            return delegate.capabilities();
        }

        public SchemaManager schemas() {
            throw new TavaException.Capability("Schema operations are unavailable inside a session");
        }

        public EntityStore entities() {
            return store;
        }

        public NativeAccess nativeAccess() {
            return store.nativeAccess();
        }

        public void close() {}
    }

    /**
     * Returns access to the adapter's native driver API.
     *
     * <p>Inside a JDBC transaction or session, use a native callback on the owning thread. The callback borrows the
     * pinned connection and must leave closing, committing, and rolling back to Tava.
     *
     * @return native access facade
     */
    public @NotNull NativeAccess nativeAccess() {
        EntityStore scope = adapter instanceof TransactionAdapter transaction
                ? transaction.store()
                : adapter instanceof SessionAdapter session ? session.store() : transactionStore.get();
        NativeAccess access = withLifecycle(() -> scope == null ? adapter.nativeAccess() : scope.nativeAccess());
        return new NativeAccess() {
            private NativeAccess access() {
                EntityStore active = scope == null ? transactionStore.get() : scope;
                return active == null ? access : active.nativeAccess();
            }

            @Override
            @SuppressWarnings("deprecation")
            public <T> T nativeHandle(Class<T> type) {
                return withLifecycle(() -> access().nativeHandle(type));
            }

            @Override
            public <T, R> @Nullable R withNative(Class<T> type, Function<T, R> callback) {
                return withLifecycle(() -> access().withNative(type, callback));
            }
        };
    }

    /**
     * Returns a native driver handle of the requested type.
     *
     * @param <T> native handle type
     * @param type class token for the requested handle
     * @return native handle
     * @deprecated Use {@link #nativeAccess()} and {@link NativeAccess#withNative(Class, Function)} to scope handle use
     *     to a callback.
     */
    @Deprecated(since = "1.3.0", forRemoval = false)
    @SuppressWarnings("deprecation")
    public <T> @NotNull T nativeHandle(final @NotNull Class<T> type) {
        return nativeAccess().nativeHandle(type);
    }

    @NotNull
    Adapter adapter() {
        return adapter;
    }

    /** Waits for active operations and closes the adapter. This method has no deadline. */
    @Override
    public void close() {
        checkClose();
        Lock close = lifecycle.writeLock();
        close.lock();
        try {
            closeAdapter();
        } finally {
            close.unlock();
        }
    }

    /**
     * Waits up to the timeout for active operations before closing the adapter. A timeout leaves the instance open. The
     * timeout bounds waiting for operations; configure driver timeouts separately for adapter cleanup itself.
     *
     * @param timeout non-negative maximum wait for active operations
     * @return true if closed, false if active operations did not finish before the timeout
     * @throws InterruptedException if interrupted while waiting
     * @since 1.3.0
     */
    public boolean close(Duration timeout) throws InterruptedException {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) throw new IllegalArgumentException("timeout must not be negative");
        checkClose();
        Lock close = lifecycle.writeLock();
        if (!close.tryLock(timeout.toNanos(), TimeUnit.NANOSECONDS)) return false;
        try {
            closeAdapter();
            return true;
        } finally {
            close.unlock();
        }
    }

    private void checkClose() {
        if (transactionStore.get() != null || lifecycle.getReadHoldCount() > 0)
            throw new TavaException.Capability("Cannot close Tava inside an active operation");
    }

    private void closeAdapter() {
        if (closed) return;
        closed = true;
        adapter.close();
    }
}
