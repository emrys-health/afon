package health.emrys.afon.config.annotations;

import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.StackComponentId;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * What an {@link AfonProperty} is, for {@code config-validate} to report: what it enables, in the file it goes in.  Every property has it.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface PropertyInfo {

    /**
     * @return what the property sets or enables, in a few words
     */
    String value();

    /**
     * @return whether every stack needs it, of its cloud if it has one; for one that only some components need, see {@link RequiredBy}
     */
    boolean required() default false;

    /**
     * @return what is used when it is not set, if anything
     */
    String defaultTo() default "";

    /**
     * @return whether it goes in a {@code secret*.properties} file, rather than an {@code afon*.properties} one
     */
    boolean secret() default false;

    /**
     * @return whether to report it as optional when it is not set: not so for those that the project commands set, or that are deprecated
     */
    boolean report() default true;

    /**
     * @return the components that use it, to report it as optional for their stacks only; for any stack if none.  Only for an optional property
     */
    StackComponentId[] usedBy() default {};
}
