package eu.mikart.tava.schema.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares a database collation for a record component (for example {@code "NOCASE"} or {@code "utf8mb4_unicode_ci"}).
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.RECORD_COMPONENT)
public @interface Collation {
    /**
     * Returns the database collation name.
     *
     * @return collation name
     */
    String value();
}
