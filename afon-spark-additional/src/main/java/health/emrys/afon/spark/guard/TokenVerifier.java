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
import com.nimbusds.jwt.proc.ConfigurableJWTProcessor;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;

import java.net.URL;
import java.text.ParseException;
import java.util.Set;

/**
 * Checks an OIDC access token of the realm, as Polaris does: signed with one of the realm's keys, which are read from
 * its JWKS endpoint and cached, by RS256 alone, which is what KeyCloak signs with, so that neither {@code none} nor a key of
 * another kind is taken; issued by the realm; for the TRE's own audience; by the project's own browser client (in {@code azp}),
 * whose login flow has the project-membership deny step and sets the second factor; with an {@code acr} the project requires,
 * so a password alone is refused; of {@code typ} {@code Bearer}, so that an ID token of the same realm is refused; naming
 * the project this driver belongs to in its {@code project} claim, so that a session follows the project the member signed
 * in to rather than the person; and not expired, with a minute's leeway for the clocks.
 */
public final class TokenVerifier {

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
     * @param audience the audience the TRE requires, eg {@code afon-tre-<project>}: a token meant for another consumer cannot be replayed here
     * @param acr      the {@code acr} the TRE requires, eg {@code mfa}: a token of a password alone is refused
     * @param azp      the client id that minted the token, the TRE project's own browser client: a token from any other client of the realm is refused
     * @param project  the id of the project this driver belongs to, which the token's {@code project} claim must be: a token of another project is refused
     * @param keysUrl  the realm's JWKS endpoint
     */
    public TokenVerifier(String issuer, String audience, String acr, String azp, String project, URL keysUrl) {
        this(issuer, audience, acr, azp, project,
             JWKSourceBuilder.create(keysUrl, new DefaultResourceRetriever(KEYS_TIMEOUT_MILLIS, KEYS_TIMEOUT_MILLIS))
                             .retrying(true)
                             .build());
    }

    public TokenVerifier(String issuer, String audience, String acr, String azp, String project, JWKSource<SecurityContext> keys) {
        require(issuer,   "the issuer of the tokens");
        require(audience, "the audience of the tokens");
        require(acr,      "the acr of the tokens");
        require(azp,      "the authorised party (azp) of the tokens");
        require(project,  "the project of the tokens");
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(Set.of(JWSAlgorithm.RS256), keys));
        JWTClaimsSet expected = new JWTClaimsSet.Builder().issuer(issuer)
                                                          .audience(audience)
                                                          .claim("acr", acr)
                                                          .claim("azp", azp)
                                                          .claim("typ", "Bearer")
                                                          .claim("project", project)
                                                          .build();
        processor.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(expected,
                                                                        Set.of("sub", "exp", "aud", "acr", "project")));
    }

    private static void require(String value, String what) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(what + " is not given");
        }
    }

    /**
     * @return the subject of the token, the user's immutable id in the realm
     */
    public String subject(String token) throws BadTokenException {
        if (token == null || token.isBlank()) {
            throw new BadTokenException("no token", null);
        }
        try {
            String subject = processor.process(token, null).getSubject();
            if (subject == null || subject.isBlank()) {
                throw new BadTokenException("the token names no subject", null);
            }
            String subject2 = verifiedClaims(token).getSubject();
            if (subject2 == null || subject2.isBlank()) {
                throw new BadTokenException("the token names no subject", null);
            }
            return subject;
        } catch (ParseException | BadJOSEException | JOSEException e) {
            throw new BadTokenException(e.getMessage(), e);
        }
    }

    /**
     * @return the verified claims of the token, after signature, issuer and expiry are checked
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
