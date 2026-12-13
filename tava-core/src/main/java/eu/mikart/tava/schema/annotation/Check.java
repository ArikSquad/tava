package eu.mikart.tava.schema.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Declares a SQL {@code CHECK} constraint on an entity record or record component. */
@Documented
@Repeatable(Checks.class)
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.RECORD_COMPONENT})
public @interface Check {
    /**
     * Returns the optional constraint name.
     *
     * @return constraint name, or empty string for an unnamed constraint
     */
    String name() default "";

    /**
     * Returns the SQL boolean check expression.
     *
     * @return SQL check expression
     */
    String value();
}
