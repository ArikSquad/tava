package eu.mikart.tava.schema.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Container annotation for repeatable {@link ForeignKey} declarations. */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.RECORD_COMPONENT})
public @interface ForeignKeys {
    /**
     * Returns the declared foreign keys.
     *
     * @return declared foreign keys
     */
    ForeignKey[] value();
}
