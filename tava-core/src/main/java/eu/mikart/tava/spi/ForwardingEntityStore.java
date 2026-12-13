package eu.mikart.tava.spi;

import eu.mikart.tava.data.EntityRecord;
import eu.mikart.tava.data.Identity;
import eu.mikart.tava.data.MutationResult;
import eu.mikart.tava.data.Page;
import eu.mikart.tava.query.Aggregation;
import eu.mikart.tava.query.Mutation;
import eu.mikart.tava.query.Predicate;
import eu.mikart.tava.query.Query;
import eu.mikart.tava.query.QueryDiagnostics;
import java.util.List;
import java.util.Optional;
import org.jetbrains.annotations.Nullable;

/**
 * Forwards entity operations, including adapter-specific result and batch behavior. The default single-record lookup
 * uses this store's {@link #find} so overrides also apply to those lookups.
 *
 * @since 1.3.0
 */
public abstract class ForwardingEntityStore implements EntityStore {
    /**
     * Creates a forwarding store.
     *
     * @since 1.3.0
     */
    protected ForwardingEntityStore() {}

    /**
     * Returns the delegate for the operation currently being forwarded.
     *
     * @return the current operation delegate
     * @since 1.3.0
     */
    protected abstract EntityStore delegate();

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public NativeAccess nativeAccess() {
        return delegate().nativeAccess();
    }

    @Override
    public Optional<Number> incrementReturning(
            String entity, Identity key, String field, Number amount, boolean create) {
        return delegate().incrementReturning(entity, key, field, amount, create);
    }

    @Override
    public List<EntityRecord> aggregate(String entity, Aggregation aggregation) {
        return delegate().aggregate(entity, aggregation);
    }

    @Override
    public Object insertReturningKey(String entity, EntityRecord record, String keyColumn) {
        return delegate().insertReturningKey(entity, record, keyColumn);
    }

    @Override
    public Object upsertReturningKey(
            String entity, Identity key, EntityRecord insert, Mutation update, String returnColumn) {
        return delegate().upsertReturningKey(entity, key, insert, update, returnColumn);
    }

    @Override
    public List<EntityRecord> querySql(String sql, List<?> parameters) {
        return delegate().querySql(sql, parameters);
    }

    @Override
    public long executeSql(String sql, List<?> parameters) {
        return delegate().executeSql(sql, parameters);
    }

    @Override
    public long count(String entity, Predicate predicate) {
        return delegate().count(entity, predicate);
    }
    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public boolean exists(String entity, Predicate predicate) {
        return delegate().exists(entity, predicate);
    }
    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public QueryDiagnostics explain(String entity, Query query) {
        return delegate().explain(entity, query);
    }

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public EntityRecord insert(String entity, EntityRecord record) {
        return delegate().insert(entity, record);
    }

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public List<EntityRecord> insert(String entity, List<EntityRecord> records) {
        return delegate().insert(entity, records);
    }

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public Page<EntityRecord> find(String entity, Query query) {
        return delegate().find(entity, query);
    }

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public Page<EntityRecord> find(String entity, Query query, Class<? extends Record> sourceType) {
        return delegate().find(entity, query, sourceType);
    }

    @Override
    public long update(String entity, Predicate predicate, Mutation mutation) {
        return delegate().update(entity, predicate, mutation);
    }

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public long delete(String entity, Predicate predicate) {
        return delegate().delete(entity, predicate);
    }

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public MutationResult insertResult(String entity, EntityRecord record) {
        return delegate().insertResult(entity, record);
    }

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public MutationResult updateResult(String entity, Predicate predicate, Mutation mutation) {
        return delegate().updateResult(entity, predicate, mutation);
    }

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public MutationResult deleteResult(String entity, Predicate predicate) {
        return delegate().deleteResult(entity, predicate);
    }

    /**
     * {@inheritDoc}
     *
     * @since 1.3.0
     */
    @Override
    public MutationResult upsert(String entity, Predicate identity, EntityRecord insert, Mutation update) {
        return delegate().upsert(entity, identity, insert, update);
    }

    @Override
    public MutationResult upsert(
            String entity, Predicate identity, EntityRecord insert, Mutation update, @Nullable Predicate condition) {
        return delegate().upsert(entity, identity, insert, update, condition);
    }

    @Override
    public Optional<EntityRecord> upsertReturning(
            String entity,
            Identity key,
            EntityRecord insert,
            Mutation update,
            @Nullable Predicate condition,
            List<String> returnColumns) {
        return delegate().upsertReturning(entity, key, insert, update, condition, returnColumns);
    }

    @Override
    public List<MutationResult> insertIfAbsent(String entity, List<EntityRecord> records) {
        return delegate().insertIfAbsent(entity, records);
    }

    @Override
    public List<MutationResult> upsert(
            String entity, List<Predicate> identities, List<EntityRecord> inserts, List<Mutation> updates) {
        return delegate().upsert(entity, identities, inserts, updates);
    }
}
