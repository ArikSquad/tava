package eu.mikart.tava.spi;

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
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.jetbrains.annotations.Nullable;

/**
 * Adapts driver failures at the portable API boundary while retaining native access.
 *
 * @since 1.3.0
 */
public final class ExceptionTranslatingAdapter implements Adapter {
    private final Adapter adapter;
    private final UnaryOperator<RuntimeException> translator;

    /**
     * Creates an adapter facade that translates runtime failures from portable operations.
     *
     * @param adapter underlying adapter
     * @param translator maps a driver failure to its portable exception
     * @throws NullPointerException if the adapter or translator is {@code null}
     * @since 1.3.0
     */
    public ExceptionTranslatingAdapter(Adapter adapter, UnaryOperator<RuntimeException> translator) {
        this.adapter = Objects.requireNonNull(adapter);
        this.translator = Objects.requireNonNull(translator);
    }

    private <T> T call(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (RuntimeException failure) {
            throw translator.apply(failure);
        }
    }

    private EntityStore store(EntityStore store) {
        return new EntityStore() {
            public Optional<EntityRecord> findOne(String entity, Predicate predicate) {
                return call(() -> store.findOne(entity, predicate));
            }

            @Override
            public Optional<EntityRecord> findOne(String entity, Query query) {
                return call(() -> store.findOne(entity, query));
            }

            @Override
            public Optional<EntityRecord> findOne(
                    String entity, Query query, @Nullable Class<? extends Record> sourceType) {
                return call(() -> store.findOne(entity, query, sourceType));
            }

            public NativeAccess nativeAccess() {
                return store.nativeAccess();
            }

            @Override
            public Optional<Number> incrementReturning(
                    String entity, Identity key, String field, Number amount, boolean create) {
                return call(() -> store.incrementReturning(entity, key, field, amount, create));
            }

            @Override
            public List<EntityRecord> aggregate(String entity, Aggregation aggregation) {
                return call(() -> store.aggregate(entity, aggregation));
            }

            @Override
            public Page<EntityRecord> find(String entity, Query query, Class<? extends Record> sourceType) {
                return call(() -> store.find(entity, query, sourceType));
            }

            @Override
            public Object insertReturningKey(String entity, EntityRecord record, String keyColumn) {
                return call(() -> store.insertReturningKey(entity, record, keyColumn));
            }

            @Override
            public Object upsertReturningKey(
                    String entity, Identity key, EntityRecord insert, Mutation update, String returnColumn) {
                return call(() -> store.upsertReturningKey(entity, key, insert, update, returnColumn));
            }

            @Override
            public List<EntityRecord> querySql(String sql, List<?> parameters) {
                return call(() -> store.querySql(sql, parameters));
            }

            @Override
            public long executeSql(String sql, List<?> parameters) {
                return call(() -> store.executeSql(sql, parameters));
            }

            public long count(String entity, Predicate predicate) {
                return call(() -> store.count(entity, predicate));
            }

            public boolean exists(String entity, Predicate predicate) {
                return call(() -> store.exists(entity, predicate));
            }

            public QueryDiagnostics explain(String entity, Query query) {
                return call(() -> store.explain(entity, query));
            }

            public EntityRecord insert(String entity, EntityRecord record) {
                return call(() -> store.insert(entity, record));
            }

            public List<EntityRecord> insert(String entity, List<EntityRecord> records) {
                return call(() -> store.insert(entity, records));
            }

            public Page<EntityRecord> find(String entity, Query query) {
                return call(() -> store.find(entity, query));
            }

            public long update(String entity, Predicate predicate, Mutation mutation) {
                return call(() -> store.update(entity, predicate, mutation));
            }

            public long delete(String entity, Predicate predicate) {
                return call(() -> store.delete(entity, predicate));
            }

            public MutationResult insertResult(String entity, EntityRecord record) {
                return call(() -> store.insertResult(entity, record));
            }

            public MutationResult updateResult(String entity, Predicate predicate, Mutation mutation) {
                return call(() -> store.updateResult(entity, predicate, mutation));
            }

            public MutationResult deleteResult(String entity, Predicate predicate) {
                return call(() -> store.deleteResult(entity, predicate));
            }

            public MutationResult upsert(String entity, Predicate identity, EntityRecord insert, Mutation update) {
                return call(() -> store.upsert(entity, identity, insert, update));
            }

            @Override
            public MutationResult upsert(
                    String entity,
                    Predicate identity,
                    EntityRecord insert,
                    Mutation update,
                    @Nullable Predicate condition) {
                return call(() -> store.upsert(entity, identity, insert, update, condition));
            }

            @Override
            public Optional<EntityRecord> upsertReturning(
                    String entity,
                    Identity key,
                    EntityRecord insert,
                    Mutation update,
                    @Nullable Predicate condition,
                    List<String> returnColumns) {
                return call(() -> store.upsertReturning(entity, key, insert, update, condition, returnColumns));
            }

            @Override
            public List<MutationResult> insertIfAbsent(String entity, List<EntityRecord> records) {
                return call(() -> store.insertIfAbsent(entity, records));
            }

            @Override
            public List<MutationResult> upsert(
                    String entity, List<Predicate> identities, List<EntityRecord> inserts, List<Mutation> updates) {
                return call(() -> store.upsert(entity, identities, inserts, updates));
            }
        };
    }

    private SchemaPlan plan(SchemaPlan plan) {
        return new SchemaPlan(
                plan.changes(),
                () -> call(() -> {
                    plan.apply(new ApplyOptions(true, true));
                    return null;
                }));
    }

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public String name() {
        return adapter.name();
    }

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public Capabilities capabilities() {
        return adapter.capabilities();
    }

    /**
     * Returns a store that translates runtime failures from portable operations.
     *
     * @return translating entity store
     * @since 1.3.0
     */
    @Override
    public EntityStore entities() {
        return store(adapter.entities());
    }

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public NativeAccess nativeAccess() {
        return adapter.nativeAccess();
    }

    /**
     * Returns a schema manager that translates runtime failures from portable operations.
     *
     * @return translating schema manager
     * @since 1.3.0
     */
    @Override
    public SchemaManager schemas() {
        SchemaManager manager = adapter.schemas();
        return new SchemaManager() {
            public Schema inspect() {
                return call(manager::inspect);
            }

            public SchemaPlan plan(Schema desired) {
                return call(() -> ExceptionTranslatingAdapter.this.plan(manager.plan(desired)));
            }

            public SchemaPlan plan(Schema desired, SchemaRenames renames) {
                return call(() -> ExceptionTranslatingAdapter.this.plan(manager.plan(desired, renames)));
            }

            public SchemaPlan planExact(Schema desired) {
                return call(() -> ExceptionTranslatingAdapter.this.plan(manager.planExact(desired)));
            }
        };
    }

    /**
     * Returns a transaction manager that translates runtime failures from portable operations.
     *
     * @return translating transaction manager
     * @since 1.3.0
     */
    @Override
    public TransactionManager transactions() {
        return new TransactionManager() {
            public <R> R transaction(Function<EntityStore, R> callback) {
                return call(
                        () -> adapter.transactions().transaction(transaction -> callback.apply(store(transaction))));
            }
        };
    }

    @Override
    public <R> R session(boolean readOnly, Function<EntityStore, R> callback) {
        return call(() -> adapter.session(readOnly, sessionStore -> callback.apply(store(sessionStore))));
    }

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public void close() {
        call(() -> {
            adapter.close();
            return null;
        });
    }
}
