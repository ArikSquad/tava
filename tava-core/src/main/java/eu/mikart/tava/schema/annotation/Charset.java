package eu.mikart.tava.schema.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares a database character set for a record component on dialects that support per-column charsets (e.g. MySQL).
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.RECORD_COMPONENT)
public @interface Charset {
    /**
     * Returns the database character set name (for example {@code "utf8mb4"}).
     *
     * @return character set name
     */
    String value();
}
