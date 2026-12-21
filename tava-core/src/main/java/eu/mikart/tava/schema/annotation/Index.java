package eu.mikart.tava.schema.annotation;

import eu.mikart.tava.query.Sort;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Declares an index on an {@link Entity} record or on an individual record component. */
@Documented
@Repeatable(Indexes.class)
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.RECORD_COMPONENT})
public @interface Index {
    /**
     * Returns the index name, or an empty string to derive one from the entity and fields.
     *
     * @return explicit index name, or empty string
     */
    String name() default "";

    /**
     * Returns the indexed field names in order. When placed on a record component and left empty, defaults to that
     * component's mapped field name.
     *
     * @return indexed field names
     */
    String[] fields() default {};

    /**
     * Returns whether the index enforces uniqueness.
     *
     * @return {@code true} for a unique index
     */
    boolean unique() default false;

    /**
     * Returns per-column sort directions matching {@link #fields()}. Empty defaults all columns to
     * {@link Sort.Direction#ASC}.
     *
     * @return sort directions per indexed column
     */
    Sort.Direction[] directions() default {};

    /**
     * Returns per-column collation names matching {@link #fields()} (for example {@code "NOCASE"}). Empty entries use
     * the column's default collation.
     *
     * @return collation names per indexed column
     */
    String[] collations() default {};

    /**
     * Returns per-column SQL expressions matching {@link #fields()} for functional/expression indexes (for example
     * {@code "LOWER(player_name)"}). Empty entries index the column directly.
     *
     * @return SQL expressions per indexed column
     */
    String[] expressions() default {};
}
