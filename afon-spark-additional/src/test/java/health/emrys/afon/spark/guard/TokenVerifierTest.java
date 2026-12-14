package health.emrys.afon.spark.guard;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TokenVerifierTest {

    private final Tokens        tokens   = new Tokens();
    private final TokenVerifier verifier = tokens.verifier();

    @Test
    void aTokenOfTheRealmIsOfItsSubject() throws Exception {
        assertThat(verifier.subject(tokens.token())).isEqualTo(Tokens.SUBJECT);
    }

    @Test
    void noTokenIsRefused() {
        assertThatThrownBy(() -> verifier.subject(null)).isInstanceOf(TokenVerifier.BadTokenException.class);
        assertThatThrownBy(() -> verifier.subject(" ")).isInstanceOf(TokenVerifier.BadTokenException.class);
        assertThatThrownBy(() -> verifier.subject("not.a.token")).isInstanceOf(TokenVerifier.BadTokenException.class);
    }

    @Test
    void aTokenSignedWithAnotherKeyIsRefused() {
        String forged = tokens.signed(tokens.claims().build(), tokens.other);

        assertThatThrownBy(() -> verifier.subject(forged)).isInstanceOf(TokenVerifier.BadTokenException.class);
    }

    @Test
    void aTokenSignedByAnotherAlgorithmOrNotAtAllIsRefused() {
        assertThatThrownBy(() -> verifier.subject(tokens.hmacSigned())).isInstanceOf(TokenVerifier.BadTokenException.class);
        assertThatThrownBy(() -> verifier.subject(tokens.unsigned())).isInstanceOf(TokenVerifier.BadTokenException.class);
    }

    @Test
    void aTokenOfAnotherIssuerIsRefused() {
        String token = tokens.signed(tokens.claims().issuer("https://oidc.example/realms/other").build(), tokens.key);

        assertThatThrownBy(() -> verifier.subject(token)).isInstanceOf(TokenVerifier.BadTokenException.class);
    }

    @Test
    void anExpiredTokenIsRefused() {
        Date   twoMinutesAgo = Date.from(Instant.now().minus(Duration.ofMinutes(2)));
        String token         = tokens.signed(tokens.claims().expirationTime(twoMinutesAgo).build(), tokens.key);

        assertThatThrownBy(() -> verifier.subject(token)).isInstanceOf(TokenVerifier.BadTokenException.class);
    }

    @Test
    void aTokenWithNoSubjectOrNoExpiryIsRefused() {
        String noSubject = tokens.signed(tokens.claims().subject(null).build(), tokens.key);
        String noExpiry  = tokens.signed(tokens.claims().expirationTime(null).build(), tokens.key);

        assertThatThrownBy(() -> verifier.subject(noSubject)).isInstanceOf(TokenVerifier.BadTokenException.class);
        assertThatThrownBy(() -> verifier.subject(noExpiry)).isInstanceOf(TokenVerifier.BadTokenException.class);
    }

    @Test
    void aTokenOfAnotherAudienceIsRefused() {
        String another = tokens.signed(tokens.claims().audience("afon-tre-another").build(), tokens.key);
        String missing = tokens.signed(tokens.claims().audience((String) null).build(), tokens.key);

        assertThatThrownBy(() -> verifier.subject(another)).isInstanceOf(TokenVerifier.BadTokenException.class);
        assertThatThrownBy(() -> verifier.subject(missing)).isInstanceOf(TokenVerifier.BadTokenException.class);
    }

    @Test
    void aTokenWithALowerOrNoAcrIsRefused() {
        String lower   = tokens.signed(tokens.claims().claim("acr", "1").build(), tokens.key);
        String missing = tokens.signed(tokens.claims().claim("acr", null).build(), tokens.key);

        assertThatThrownBy(() -> verifier.subject(lower)).isInstanceOf(TokenVerifier.BadTokenException.class);
        assertThatThrownBy(() -> verifier.subject(missing)).isInstanceOf(TokenVerifier.BadTokenException.class);
    }

    @Test
    void aTokenFromAnotherClientIsRefused() {
        String another = tokens.signed(tokens.claims().claim("azp", "afon-mfa-cli").build(), tokens.key);

        assertThatThrownBy(() -> verifier.subject(another)).isInstanceOf(TokenVerifier.BadTokenException.class);
    }

    @Test
    void anIdTokenIsRefused() {
        String id = tokens.signed(tokens.claims().claim("typ", "ID").build(), tokens.key);

        assertThatThrownBy(() -> verifier.subject(id)).isInstanceOf(TokenVerifier.BadTokenException.class);
    }

    @Test
    void aTokenOfAnotherProjectOrWithNoProjectIsRefused() {
        String another = tokens.signed(tokens.claims().claim("project", "project-b").build(), tokens.key);
        String missing = tokens.signed(tokens.claims().claim("project", null).build(), tokens.key);

        assertThatThrownBy(() -> verifier.subject(another)).isInstanceOf(TokenVerifier.BadTokenException.class);
        assertThatThrownBy(() -> verifier.subject(missing)).isInstanceOf(TokenVerifier.BadTokenException.class);
    }
    @Test
    void aTokenWithTheTresAudienceAmongOthersIsTaken() throws Exception {
        String token = tokens.signed(tokens.claims().audience(List.of("afon-dp-audience", Tokens.AUDIENCE, "account")).build(), tokens.key);

        assertThat(verifier.subject(token)).isEqualTo(Tokens.SUBJECT);
    }

    @Test
    void aTokenWhoseProjectsIncludeTheDriversIsTaken() throws Exception {
        String token = tokens.signed(tokens.claims().claim("project", List.of("project-b", Tokens.PROJECT)).build(), tokens.key);

        assertThat(verifier.subject(token)).isEqualTo(Tokens.SUBJECT);
    }

    @Test
    void aProjectThatIsNotAListIsRefused() {
        String token = tokens.signed(tokens.claims().claim("project", Map.of("id", Tokens.PROJECT)).build(), tokens.key);

        assertThatThrownBy(() -> verifier.subject(token)).isInstanceOf(TokenVerifier.BadTokenException.class);
    }

    @Test
    void withoutAProjectsRequirementsAnyTokenOfTheRealmIsTaken() throws Exception {
        TokenVerifier realmOnly = new TokenVerifier(Tokens.ISSUER, null, " ", null, "",
                                                    new ImmutableJWKSet<>(new JWKSet(tokens.key.toPublicJWK())));
        String bare = tokens.signed(new JWTClaimsSet.Builder().issuer(Tokens.ISSUER).subject(Tokens.SUBJECT).claim("typ", "Bearer")
                                                              .expirationTime(Date.from(Instant.now().plus(Duration.ofHours(1)))).build(),
                                    tokens.key);

        assertThat(realmOnly.subject(bare)).isEqualTo(Tokens.SUBJECT);
        assertThat(realmOnly.subject(tokens.token())).isEqualTo(Tokens.SUBJECT);
    }

    @Test
    void theIssuerIsRequired() {
        assertThatThrownBy(() -> new TokenVerifier(" ", null, null, null, null, new ImmutableJWKSet<>(new JWKSet(tokens.key.toPublicJWK()))))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
