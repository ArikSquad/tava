package eu.mikart.tava.schema.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Declares a SQL {@code DEFAULT} expression for a record component. */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.RECORD_COMPONENT)
public @interface Default {
    /**
     * Returns the SQL default expression (for example {@code "0"}, {@code "'pending'"}, or {@code "TRUE"}).
     *
     * @return SQL default expression
     */
    String value();
}
