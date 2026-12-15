package health.emrys.afon.cdk.configs;

import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;

import java.util.Optional;

import static health.emrys.afon.config.AfonProperty.OIDC_ACR;
import static health.emrys.afon.config.AfonProperty.OIDC_AUDIENCE;
import static health.emrys.afon.config.AfonProperty.OIDC_REQUIRE_TRUST;
import static health.emrys.afon.config.AfonProperty.PROJECT_ID;

/**
 * What the consumers of a project stack's tokens require of them, from its config: the audience of the project stack's
 * client, eg its TRE's, the {@code acr} that proves a second factor and, for a TRE, the project stack's id.  The template of
 * the config has the keys of a project's, empty, so that a key alone is not a project stack: a stack that does not set the
 * audience and the {@code acr} has no trust, and its consumers check only that a token is of the realm, unless
 * {@link AfonProperty#OIDC_REQUIRE_TRUST} is {@code true}, when such a stack is refused.
 *
 * @param audience  the audience a token must carry, {@code OIDC_AUDIENCE}
 * @param acr       the {@code acr} a token must carry, {@code OIDC_ACR}
 * @param projectId the project stack's id, {@code PROJECT_ID}, or null when it is not set, as for a Data Provider
 */
public record ProjectTrust(String audience, String acr, String projectId) {

    /**
     * @return the trust of the project stack, or nothing when the config does not set both its audience and its {@code acr}
     * @throws IllegalStateException when it does not, and {@link AfonProperty#OIDC_REQUIRE_TRUST} is {@code true}
     */
    public static Optional<ProjectTrust> of(AfonPropertyProvider properties) {
        Optional<String> audience = valueOf(properties, OIDC_AUDIENCE);
        Optional<String> acr      = valueOf(properties, OIDC_ACR);
        if (audience.isEmpty() || acr.isEmpty()) {
            requireNotStrict(properties, audience.isEmpty() ? OIDC_AUDIENCE : OIDC_ACR);
            return Optional.empty();
        }
        return Optional.of(new ProjectTrust(audience.get(), acr.get(), valueOf(properties, PROJECT_ID).orElse(null)));
    }

    /**
     * @return whether the config asks that a stack that cannot check the audience and the {@code acr} of its tokens is refused
     */
    public static boolean isStrict(AfonPropertyProvider properties) {
        return properties.hasProperty(OIDC_REQUIRE_TRUST) && "true".equalsIgnoreCase(properties.getValue(OIDC_REQUIRE_TRUST, "").trim());
    }

    /**
     * @throws IllegalStateException when the config is strict, as the stack is then refused for not setting {@code missing}
     */
    static void requireNotStrict(AfonPropertyProvider properties, AfonProperty missing) {
        if (isStrict(properties)) {
            throw new IllegalStateException(missing + " is not set, and " + OIDC_REQUIRE_TRUST + " is true, so the stack would not check that a token is for it: "
                                            + "set " + OIDC_AUDIENCE + " and " + OIDC_ACR + ", or unset " + OIDC_REQUIRE_TRUST);
        }
    }

    /**
     * @return the value of the property, or nothing when it is unset or blank
     */
    static Optional<String> valueOf(AfonPropertyProvider properties, AfonProperty property) {
        return properties.hasProperty(property)
               ? Optional.ofNullable(properties.getValue(property)).filter(value -> !value.isBlank())
               : Optional.empty();
    }
}
