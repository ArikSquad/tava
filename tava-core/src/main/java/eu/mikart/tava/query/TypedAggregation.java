package eu.mikart.tava.query;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * A grouped aggregation whose field references belong to one record type.
 *
 * @param <R> owning record type
 */
public final class TypedAggregation<R extends Record> {
    private final Aggregation aggregation;

    private TypedAggregation(Aggregation aggregation) {
        this.aggregation = aggregation;
    }

    /**
     * Drops record ownership at a dynamic API boundary.
     *
     * @return portable aggregation
     */
    public Aggregation untyped() {
        return aggregation;
    }

    /**
     * Creates a builder for the supplied record type.
     *
     * @param <R> owning record type
     * @param owner record class
     * @return typed aggregation builder
     */
    public static <R extends Record> Builder<R> builder(Class<R> owner) {
        Objects.requireNonNull(owner, "owner");
        return new Builder<>();
    }

    /**
     * Collects filter, grouping, and metric expressions for a single record type.
     *
     * @param <R> owning record type
     */
    public static final class Builder<R extends Record> {
        private Predicate predicate = Predicate.all();
        private final List<String> groupBy = new ArrayList<>();
        private final List<Aggregation.Metric> metrics = new ArrayList<>();

        private Builder() {}

        /**
         * Sets the filter applied before grouping.
         *
         * @param filter condition selecting records
         * @return this builder
         */
        public Builder<R> where(TypedQuery.Filter<R> filter) {
            this.predicate = Objects.requireNonNull(filter, "filter").predicate();
            return this;
        }

        /**
         * Appends group key fields.
         *
         * @param fields group key fields
         * @return this builder
         */
        @SafeVarargs
        public final Builder<R> groupBy(FieldRef<R, ?>... fields) {
            Arrays.stream(fields).map(FieldRef::name).forEach(groupBy::add);
            return this;
        }

        /**
         * Adds a row count metric.
         *
         * @param alias result field name
         * @return this builder
         */
        public Builder<R> count(String alias) {
            metrics.add(Aggregation.Metric.count(alias));
            return this;
        }

        /**
         * Adds a conditional row count metric.
         *
         * @param alias result field name
         * @param filter condition selecting rows to count
         * @return this builder
         */
        public Builder<R> countWhere(String alias, TypedQuery.Filter<R> filter) {
            metrics.add(Aggregation.Metric.countWhere(
                    alias, Objects.requireNonNull(filter, "filter").predicate()));
            return this;
        }

        /**
         * Adds a sum metric.
         *
         * @param alias result field name
         * @param field numeric source field
         * @return this builder
         */
        public Builder<R> sum(String alias, FieldRef<R, ? extends Number> field) {
            metrics.add(Aggregation.Metric.sum(alias, field.name()));
            return this;
        }

        /**
         * Adds a conditional sum metric.
         *
         * @param alias result field name
         * @param field numeric source field
         * @param filter per-metric condition
         * @return this builder
         */
        public Builder<R> sumWhere(String alias, FieldRef<R, ? extends Number> field, TypedQuery.Filter<R> filter) {
            metrics.add(Aggregation.Metric.sumWhere(
                    alias,
                    field.name(),
                    Objects.requireNonNull(filter, "filter").predicate()));
            return this;
        }

        /**
         * Adds an average metric.
         *
         * @param alias result field name
         * @param field numeric source field
         * @return this builder
         */
        public Builder<R> avg(String alias, FieldRef<R, ? extends Number> field) {
            metrics.add(Aggregation.Metric.avg(alias, field.name()));
            return this;
        }

        /**
         * Adds a conditional average metric.
         *
         * @param alias result field name
         * @param field numeric source field
         * @param filter per-metric condition
         * @return this builder
         */
        public Builder<R> avgWhere(String alias, FieldRef<R, ? extends Number> field, TypedQuery.Filter<R> filter) {
            metrics.add(Aggregation.Metric.avgWhere(
                    alias,
                    field.name(),
                    Objects.requireNonNull(filter, "filter").predicate()));
            return this;
        }

        /**
         * Adds a minimum-value metric.
         *
         * @param alias result field name
         * @param field source field
         * @return this builder
         */
        public Builder<R> min(String alias, FieldRef<R, ?> field) {
            metrics.add(Aggregation.Metric.min(alias, field.name()));
            return this;
        }

        /**
         * Adds a conditional minimum-value metric.
         *
         * @param alias result field name
         * @param field source field
         * @param filter per-metric condition
         * @return this builder
         */
        public Builder<R> minWhere(String alias, FieldRef<R, ?> field, TypedQuery.Filter<R> filter) {
            metrics.add(Aggregation.Metric.minWhere(
                    alias,
                    field.name(),
                    Objects.requireNonNull(filter, "filter").predicate()));
            return this;
        }

        /**
         * Adds a maximum-value metric.
         *
         * @param alias result field name
         * @param field source field
         * @return this builder
         */
        public Builder<R> max(String alias, FieldRef<R, ?> field) {
            metrics.add(Aggregation.Metric.max(alias, field.name()));
            return this;
        }

        /**
         * Adds a conditional maximum-value metric.
         *
         * @param alias result field name
         * @param field source field
         * @param filter per-metric condition
         * @return this builder
         */
        public Builder<R> maxWhere(String alias, FieldRef<R, ?> field, TypedQuery.Filter<R> filter) {
            metrics.add(Aggregation.Metric.maxWhere(
                    alias,
                    field.name(),
                    Objects.requireNonNull(filter, "filter").predicate()));
            return this;
        }

        /**
         * Builds an immutable typed aggregation request.
         *
         * @return typed aggregation
         */
        public TypedAggregation<R> build() {
            return new TypedAggregation<>(new Aggregation(predicate, groupBy, metrics));
        }
    }
}
