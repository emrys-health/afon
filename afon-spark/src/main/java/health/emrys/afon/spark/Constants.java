package health.emrys.afon.spark;

public class Constants {

    /** The realm's URL, as its tokens name it in {@code iss}. */
    public static final String ISSUER_CONF = "spark.afon.connect.issuer";

    /** The realm's JWKS endpoint. */
    public static final String KEYS_URL_CONF = "spark.afon.connect.keysUrl";

    /*
     * What a project requires of a token: each is set by a project stack and checked only when it is set, as Polaris and Trino do.
     */

    /**
     * The audience that a token must carry, in {@code aud}: the TRE's own, so that a token meant for another consumer, eg a Data Provider's
     * Polaris, cannot be replayed as a Spark Connect session credential.
     */
    public static final String AUDIENCE_CONF = "spark.afon.connect.audience";

    /**
     * The {@code acr} that a token must carry, eg {@code mfa}: a token of a password alone, or of a flow that does not require the second factor,
     * is refused.
     */
    public static final String ACR_CONF = "spark.afon.connect.acr";

    /**
     * The client id that a token must name in {@code azp}: the TRE project's own browser client, whose login flow has the
     * project-membership deny step and sets the project's {@code acr}.  A token minted by any other client of the realm, eg
     * the realm-wide public direct-grant client, is refused.
     */
    public static final String AZP_CONF = "spark.afon.connect.azp";

    /**
     * The project that a token must name in its {@code project} claim, a list: the one this driver belongs to, so that a session follows the
     * project the member signed in to rather than the person.  A token of another project of the realm is refused.
     */
    public static final String PROJECT_CONF = "spark.afon.connect.project";

    /**
     * The header that the Spark Connect server takes the client's OIDC token from, see SparkConnectGuardInterceptor of
     * afon-spark-additional: not Spark Connect's own {@code token}, which makes the client insist on TLS, which the server does not offer.
     */
    public static final String TOKEN_HEADER = "x-afon-token";

}
