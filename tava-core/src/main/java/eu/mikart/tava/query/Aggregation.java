package eu.mikart.tava.query;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.jetbrains.annotations.Nullable;

/**
 * Computes one result per group of matching records. Group keys and metric aliases are returned as fields in each
 * result. An empty group list computes totals over the matched records. Result order is unspecified.
 *
 * @param predicate filter applied before grouping
 * @param groupBy group key fields
 * @param metrics measures to compute
 */
public record Aggregation(Predicate predicate, List<String> groupBy, List<Metric> metrics) {
    /**
     * Creates a grouped aggregation request.
     *
     * @param predicate filter applied before grouping
     * @param groupBy group key fields
     * @param metrics measures to compute
     */
    public Aggregation {
        predicate = predicate == null ? Predicate.all() : predicate;
        groupBy = List.copyOf(groupBy);
        metrics = List.copyOf(metrics);
        if (metrics.isEmpty()) throw new IllegalArgumentException("At least one metric is required");
        var names = new HashSet<String>();
        for (String field : groupBy) {
            validateField(field);
            if (!names.add(field)) throw new IllegalArgumentException("Duplicate result field: " + field);
        }
        for (Metric metric : metrics) {
            if (!names.add(metric.alias()))
                throw new IllegalArgumentException("Duplicate result field: " + metric.alias());
        }
    }

    /**
     * Copies this request with a replacement filter.
     *
     * @param filter replacement filter
     * @return request with the new filter
     */
    public Aggregation withPredicate(Predicate filter) {
        return new Aggregation(filter, groupBy, metrics);
    }

    /** Available group measures. */
    public enum Operation {
        /** Counts rows in the group. */
        COUNT,
        /** Adds numeric field values. */
        SUM,
        /** Averages numeric field values. */
        AVG,
        /** Selects the smallest field value. */
        MIN,
        /** Selects the largest field value. */
        MAX
    }

    /**
     * A measure to compute for each group, optionally filtered per metric.
     *
     * @param alias result field name
     * @param operation measure to compute
     * @param field source field, or null for row count
     * @param filter optional condition evaluated per row for this metric, or {@code null}
     */
    public record Metric(
            String alias,
            Operation operation,
            String field,
            @Nullable Predicate filter) {
        /**
         * Creates an unconditional group measure.
         *
         * @param alias result field name
         * @param operation measure to compute
         * @param field source field, or null for row count
         */
        public Metric(String alias, Operation operation, String field) {
            this(alias, operation, field, null);
        }

        /**
         * Creates a group measure.
         *
         * @param alias result field name
         * @param operation measure to compute
         * @param field source field, or null for row count
         * @param filter optional per-metric condition, or {@code null}
         */
        public Metric {
            validateField(alias);
            Objects.requireNonNull(operation, "operation");
            if (operation == Operation.COUNT) {
                if (field != null) throw new IllegalArgumentException("Row count does not take a source field");
            } else {
                validateField(field);
            }
            if (filter instanceof Predicate.All) filter = null;
        }

        /**
         * Creates a row count measure.
         *
         * @param alias result field name
         * @return count metric
         */
        public static Metric count(String alias) {
            return new Metric(alias, Operation.COUNT, null, null);
        }

        /**
         * Creates a conditional row count measure (e.g. {@code COUNT(CASE WHEN ... THEN 1 END)}).
         *
         * @param alias result field name
         * @param filter condition that must match for a row to be counted
         * @return conditional count metric
         */
        public static Metric countWhere(String alias, Predicate filter) {
            return new Metric(alias, Operation.COUNT, null, Objects.requireNonNull(filter, "filter"));
        }

        /**
         * Creates a sum measure.
         *
         * @param alias result field name
         * @param field numeric source field
         * @return sum metric
         */
        public static Metric sum(String alias, String field) {
            return new Metric(alias, Operation.SUM, field, null);
        }

        /**
         * Creates a conditional sum measure.
         *
         * @param alias result field name
         * @param field numeric source field
         * @param filter per-metric condition
         * @return conditional sum metric
         */
        public static Metric sumWhere(String alias, String field, Predicate filter) {
            return new Metric(alias, Operation.SUM, field, Objects.requireNonNull(filter, "filter"));
        }

        /**
         * Creates an average measure.
         *
         * @param alias result field name
         * @param field numeric source field
         * @return average metric
         */
        public static Metric avg(String alias, String field) {
            return new Metric(alias, Operation.AVG, field, null);
        }

        /**
         * Creates a conditional average measure.
         *
         * @param alias result field name
         * @param field numeric source field
         * @param filter per-metric condition
         * @return conditional average metric
         */
        public static Metric avgWhere(String alias, String field, Predicate filter) {
            return new Metric(alias, Operation.AVG, field, Objects.requireNonNull(filter, "filter"));
        }

        /**
         * Creates a minimum-value measure.
         *
         * @param alias result field name
         * @param field source field
         * @return min metric
         */
        public static Metric min(String alias, String field) {
            return new Metric(alias, Operation.MIN, field, null);
        }

        /**
         * Creates a conditional minimum-value measure.
         *
         * @param alias result field name
         * @param field source field
         * @param filter per-metric condition
         * @return conditional min metric
         */
        public static Metric minWhere(String alias, String field, Predicate filter) {
            return new Metric(alias, Operation.MIN, field, Objects.requireNonNull(filter, "filter"));
        }

        /**
         * Creates a maximum-value measure.
         *
         * @param alias result field name
         * @param field source field
         * @return max metric
         */
        public static Metric max(String alias, String field) {
            return new Metric(alias, Operation.MAX, field, null);
        }

        /**
         * Creates a conditional maximum-value measure.
         *
         * @param alias result field name
         * @param field source field
         * @param filter per-metric condition
         * @return conditional max metric
         */
        public static Metric maxWhere(String alias, String field, Predicate filter) {
            return new Metric(alias, Operation.MAX, field, Objects.requireNonNull(filter, "filter"));
        }
    }

    private static void validateField(String field) {
        if (field == null
                || field.isBlank()
                || field.indexOf('.') >= 0
                || field.indexOf('\0') >= 0
                || field.startsWith("$")) {
            throw new IllegalArgumentException("Expected a top-level field name: " + field);
        }
    }
}
