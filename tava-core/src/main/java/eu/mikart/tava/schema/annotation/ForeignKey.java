package eu.mikart.tava.schema.annotation;

import eu.mikart.tava.schema.ReferentialAction;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Declares a foreign-key constraint on an {@link Entity} record or a single record component. */
@Documented
@Repeatable(ForeignKeys.class)
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.RECORD_COMPONENT})
public @interface ForeignKey {
    /**
     * Returns the optional foreign-key constraint name.
     *
     * @return constraint name, or empty string to derive one
     */
    String name() default "";

    /**
     * Returns the referenced entity name, or empty when {@link #target()} is specified.
     *
     * @return referenced entity name
     */
    String entity() default "";

    /**
     * Returns the referenced entity record class, or {@code Record.class} when {@link #entity()} is specified.
     *
     * @return referenced record class
     */
    Class<? extends Record> target() default Record.class;

    /**
     * Returns the local field names. When placed on a record component and left empty, defaults to that component's
     * mapped field name.
     *
     * @return local field names
     */
    String[] fields() default {};

    /**
     * Returns the referenced field names. When left empty and {@link #target()} is provided, defaults to the target's
     * {@link Identity} fields; otherwise defaults to {@link #fields()}.
     *
     * @return referenced field names
     */
    String[] targetFields() default {};

    /**
     * Returns the action taken when a referenced row is deleted.
     *
     * @return delete referential action
     */
    ReferentialAction onDelete() default ReferentialAction.NO_ACTION;

    /**
     * Returns the action taken when a referenced row is updated.
     *
     * @return update referential action
     */
    ReferentialAction onUpdate() default ReferentialAction.NO_ACTION;
}
