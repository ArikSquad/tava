package eu.mikart.tava.schema.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Declares dialect-specific table options appended to {@code CREATE TABLE} (e.g. {@code "ENGINE=InnoDB"}). */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface TableOptions {
    /**
     * Returns the SQL table options clause.
     *
     * @return table options SQL fragment
     */
    String value();
}
