package health.emrys.afon.cdk.configs;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Trino coordinator's JWT authentication must pin the audience when one is configured, so a realm-signed token
 * minted for another relying party (eg a {@code root} service-client token or a Data-Provider audience) is rejected
 * (CWE-294).
 */
class TrinoJwtAuthenticationConfigTest {

    private static final String REALM = "https://oidc.example/realms/polaris";
    private static final String KEYS  = "https://oidc.example/realms/polaris/protocol/openid-connect/certs";

    @Test
    void whenAnAudienceIsConfiguredTheCoordinatorRequiresIt() {
        // Attack case: a token minted for another relying party is accepted because no audience is pinned.
        // With the fix, the coordinator's generated config carries required-audience=<OIDC_AUDIENCE>, which the
        // Trino JWT authenticator uses to reject such tokens.
        String config = TrinoWorkloads.jwtAuthenticationConfig(REALM, KEYS, "cfg-2026-0002-tre");
        assertThat(config).contains("http-server.authentication.jwt.required-audience=cfg-2026-0002-tre")
                          .contains("http-server.authentication.jwt.key-file=" + KEYS)
                          .contains("http-server.authentication.jwt.required-issuer=" + REALM)
                          .contains("http-server.authentication.jwt.principal-field=polaris_principal");
    }

    @Test
    void whenNoAudienceIsConfiguredTheCoordinatorEmitsTheHistoricConfig() {
        // Backward compatibility: a deployment that never set OIDC_AUDIENCE keeps the key-file, required-issuer
        // and principal-field lines it had before and no required-audience line.
        for (String audience : new String[] { "", "   ", null }) {
            String config = TrinoWorkloads.jwtAuthenticationConfig(REALM, KEYS, audience);
            assertThat(config).contains("http-server.authentication.jwt.key-file=" + KEYS)
                              .contains("http-server.authentication.jwt.required-issuer=" + REALM)
                              .contains("http-server.authentication.jwt.principal-field=polaris_principal")
                              .doesNotContain("http-server.authentication.jwt.required-audience");
        }
    }
}
