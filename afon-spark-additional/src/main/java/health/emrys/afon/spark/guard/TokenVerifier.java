package health.emrys.afon.spark.guard;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.BadJWTException;
import com.nimbusds.jwt.proc.ConfigurableJWTProcessor;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;

import java.net.URL;
import java.text.ParseException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Checks an OIDC access token of the realm, as Polaris does: signed with one of the realm's keys, which are read from
 * its JWKS endpoint and cached, by RS256 alone, which is what KeyCloak signs with, so that neither {@code none} nor a key of
 * another kind is taken; issued by the realm; of {@code typ} {@code Bearer}, so that an ID token of the same realm is refused;
 * and not expired, with a minute's leeway for the clocks.
 *
 * <p>In a project stack it checks too what the project requires, each only when it is given, as Polaris and Trino do: that the
 * token is for the TRE's own audience, among any others it has; that it was minted by the project's own browser client (in
 * {@code azp}), whose login flow has the project-membership deny step and sets the second factor; that its {@code acr} is the
 * one the project requires, so a password alone is refused; and that its {@code project} claim, a list, names the project this
 * driver belongs to, so that a session follows the project the member signed in to rather than the person.
 */
public final class TokenVerifier {

    /** The claim that names a token's projects, a list, as KeyCloak's client-role mapper writes it. */
    static final String PROJECT_CLAIM = "project";

    /** How long a call to the realm's JWKS endpoint may take, which the first call of a client waits for, or one with a new key. */
    private static final int KEYS_TIMEOUT_MILLIS = 5_000;

    /** A token that is missing, malformed, not the realm's, or expired. */
    public static final class BadTokenException extends Exception {
        BadTokenException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final ConfigurableJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();

    /**
     * @param issuer   the realm's URL, as its tokens name it, eg {@code https://<oidc domain>/realms/polaris}
     * @param audience the audience the TRE requires, eg {@code afon-tre-<project>}, or null for none: a token meant for another consumer cannot be
     *                 replayed here
     * @param acr      the {@code acr} the TRE requires, eg {@code mfa}, or null for none: a token of a password alone is refused
     * @param azp      the client id that minted the token, the TRE project's own browser client, or null for any: a token from any other client of
     *                 the realm is refused
     * @param project  the id of the project this driver belongs to, which the token's {@code project} list must name, or null for any: a token of
     *                 another project is refused
     * @param keysUrl  the realm's JWKS endpoint
     */
    public TokenVerifier(String issuer, String audience, String acr, String azp, String project, URL keysUrl) {
        this(issuer, audience, acr, azp, project,
             JWKSourceBuilder.create(keysUrl, new DefaultResourceRetriever(KEYS_TIMEOUT_MILLIS, KEYS_TIMEOUT_MILLIS))
                             .retrying(true)
                             .build());
    }

    public TokenVerifier(String issuer, String audience, String acr, String azp, String project, JWKSource<SecurityContext> keys) {
        if (given(issuer) == null) {
            throw new IllegalArgumentException("The issuer of the tokens is not given");
        }
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(Set.of(JWSAlgorithm.RS256), keys));
        processor.setJWTClaimsSetVerifier(new ClaimsVerifier(issuer, given(audience), given(acr), given(azp), given(project)));
    }

    /** @return the value, or null when it is null or blank, so that a property that is not set asks for no check */
    private static String given(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /** Nimbus's checks of the claims, with that of the project, whose claim is a list, which an exact match cannot check. */
    private static final class ClaimsVerifier extends DefaultJWTClaimsVerifier<SecurityContext> {

        private final String project;

        ClaimsVerifier(String issuer, String audience, String acr, String azp, String project) {
            super(audience == null ? null : Set.of(audience), exactMatch(issuer, acr, azp), required(acr, azp, project), null);
            this.project = project;
        }

        private static JWTClaimsSet exactMatch(String issuer, String acr, String azp) {
            JWTClaimsSet.Builder expected = new JWTClaimsSet.Builder().issuer(issuer).claim("typ", "Bearer");
            if (acr != null) {
                expected.claim("acr", acr);
            }
            if (azp != null) {
                expected.claim("azp", azp);
            }
            return expected.build();
        }

        private static Set<String> required(String acr, String azp, String project) {
            Set<String> required = new HashSet<>(Set.of("sub", "exp"));
            if (acr != null) {
                required.add("acr");
            }
            if (azp != null) {
                required.add("azp");
            }
            if (project != null) {
                required.add(PROJECT_CLAIM);
            }
            return required;
        }

        @Override
        public void verify(JWTClaimsSet claims, SecurityContext context) throws BadJWTException {
            super.verify(claims, context);
            if (project == null) {
                return;
            }
            List<String> projects;
            try {
                projects = claims.getStringListClaim(PROJECT_CLAIM);
            } catch (ParseException e) {
                throw new BadJWTException("The " + PROJECT_CLAIM + " claim is not a list of strings", e);
            }
            if (projects == null || !projects.contains(project)) {
                throw new BadJWTException("The token is not of project " + project);
            }
        }
    }

    /**
     * @return the subject of the token, the user's immutable id in the realm
     */
    public String subject(String token) throws BadTokenException {
        String subject = verifiedClaims(token).getSubject();
        if (subject == null || subject.isBlank()) {
            throw new BadTokenException("the token names no subject", null);
        }
        return subject;
    }

    /**
     * @return the verified claims of the token, after the signature and the claims are checked
     */
    public JWTClaimsSet verifiedClaims(String token) throws BadTokenException {
        if (token == null || token.isBlank()) {
            throw new BadTokenException("no token", null);
        }
        try {
            return processor.process(token, null);
        } catch (ParseException | BadJOSEException | JOSEException e) {
            throw new BadTokenException(e.getMessage(), e);
        }
    }
}
