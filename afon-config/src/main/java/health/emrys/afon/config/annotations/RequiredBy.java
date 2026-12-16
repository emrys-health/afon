package health.emrys.afon.config.annotations;

import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.StackComponentId;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * What a stack with the component requires the {@link AfonProperty}, ie it must be set and not blank, when the conditions hold, all of them.
 * A property of a cloud, eg {@code AWS_REGION}, is only required by the stacks of that cloud, see {@link AfonProperty#cloud()}.
 * <p>
 * A property that a condition names may have {@code {CLOUD}} for the cloud of the stack, eg {@code {CLOUD}_OIDC_DOMAIN_NAME}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
@Repeatable(RequiredBy.All.class)
public @interface RequiredBy {

    /**
     * @return the components that require it; for one that every stack needs, see {@link PropertyInfo#required()}
     */
    StackComponentId[] value();

    /**
     * @return the property that, if set, stands for this one
     */
    String unlessSet() default "";

    /**
     * @return the property that, if {@code true}, means this one is not needed
     */
    String unlessTrue() default "";

    /**
     * @return the property that must be set for this one to be needed
     */
    String whenSet() default "";

    /**
     * @return the property that must be {@code true} for this one to be needed
     */
    String whenTrue() default "";

    /**
     * @return the types of catalog of the cloud, one of which must be configured for this one to be needed
     */
    String[] whenCatalogType() default {};

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    @interface All {
        RequiredBy[] value();
    }
}
