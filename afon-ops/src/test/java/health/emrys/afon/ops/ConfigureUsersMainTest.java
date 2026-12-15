package health.emrys.afon.ops;

import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.AfonUser;
import health.emrys.afon.config.AfonUserProvider;
import health.emrys.afon.security.IdentityProvider;
import health.emrys.afon.security.IdentityProvider.RedirectStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static health.emrys.afon.config.AfonProperty.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What the setup of a Polaris makes of its admin client in the identity. */
class ConfigureUsersMainTest {

    private final IdentityProvider identity = mock(IdentityProvider.class);
    private final AfonPropertyProvider properties = mock(AfonPropertyProvider.class);
    private final AfonUserProvider users = mock(AfonUserProvider.class);

    @BeforeEach
    void setUp() {
        when(properties.getValue(POLARIS_ID)).thenReturn("root");
        when(properties.getValue(POLARIS_SECRET)).thenReturn("s3cret");
        when(users.getAdmins()).thenReturn(List.of());
    }

    @Test
    void givesTheAdminClientOfADataProviderItsAudienceAndTheAcrItRequires() throws Exception {
        when(properties.hasProperty(OIDC_AUDIENCE)).thenReturn(true);
        when(properties.hasProperty(OIDC_ACR)).thenReturn(true);
        when(properties.getValue(OIDC_AUDIENCE)).thenReturn("provider-lon");
        when(properties.getValue(OIDC_ACR)).thenReturn("mfa");

        new ConfigureUsersMain(users, properties, identity).configureOidcUsers();

        verify(identity).ensureClientAudience("root", "provider-lon");
        verify(identity).ensureClientAcr("root", "mfa");
        verify(identity).ensureClientProjectClaimRole("root", "service_admin");
    }

    @Test
    void leavesTheAdminClientAsItIsWhereNothingRequiresAnAudience() throws Exception {
        new ConfigureUsersMain(users, properties, identity).configureOidcUsers();

        verify(identity, never()).ensureClientAudience(anyString(), anyString());
        verify(identity, never()).ensureClientAcr(anyString(), anyString());
        verify(identity, never()).ensureClientProjectClaimRole(anyString(), anyString());
    }

    @Test
    void leavesTheAdminClientAsItIsWhereTheConfigHasTheKeysEmpty() throws Exception {
        when(properties.hasProperty(OIDC_AUDIENCE)).thenReturn(true);
        when(properties.hasProperty(OIDC_ACR)).thenReturn(true);
        when(properties.getValue(OIDC_AUDIENCE)).thenReturn("");
        when(properties.getValue(OIDC_ACR)).thenReturn("");

        new ConfigureUsersMain(users, properties, identity).configureOidcUsers();

        verify(identity, never()).ensureClientAudience(anyString(), anyString());
        verify(identity, never()).ensureClientAcr(anyString(), anyString());
        verify(identity, never()).ensureClientProjectClaimRole(anyString(), anyString());
    }

    @Test
    void configuresRealmMfaOnEveryConfigureOidcUsersRun() throws Exception {
        // regardless of whether a Jupyter domain is configured, so that a cloud whose properties omit
        // <CLOUD>_JUPYTER_DOMAIN_NAME (supported for headless Spark/Trino clients) cannot finish with
        // the realm still bound to KeyCloak's conditional-OTP browser flow or with admin-cli accepting
        // direct grants - either of which would let one user password yield a realm-signed token
        new ConfigureUsersMain(users, properties, identity).configureOidcUsers();

        verify(identity).configureMfa();
    }

    @Test
    void configuresRealmMfaOnConfigureOidcUsersEvenForAProjectsTre() throws Exception {
        when(properties.hasProperty(OIDC_PROJECT_CLAIM)).thenReturn(true);
        when(properties.getValue(OIDC_PROJECT_CLAIM)).thenReturn("project");

        new ConfigureUsersMain(users, properties, identity).configureOidcUsers();

        verify(identity).configureMfa();
    }

    @Test
    void registersTheBrowserClientOfTheEnvWhereThereIsNoProject() throws Exception {
        when(properties.getValue(OAUTH2_CLIENT_ID)).thenReturn("env-client");
        when(properties.getValue(OAUTH2_CLIENT_SECRET)).thenReturn("env-secret");

        new ConfigureUsersMain(users, properties, identity).configureJupyterClient("jupyter.example.org");

        verify(identity).registerBrowserClient(eq("env-client"), eq("env-secret"), anyList(), eq(RedirectStrategy.REPLACE));
        verify(identity).configureMfa();
    }

    @Test
    void leavesTheClientOfAProjectToTheIdentityThatMakesIt() throws Exception {
        when(properties.hasProperty(OIDC_PROJECT_CLAIM)).thenReturn(true);
        when(properties.getValue(OIDC_PROJECT_CLAIM)).thenReturn("project");
        when(properties.getValue(OAUTH2_CLIENT_ID)).thenReturn("xyz-yyyy-nnnn-tre");

        new ConfigureUsersMain(users, properties, identity).configureJupyterClient("jupyter.example.org");

        verify(identity, never()).registerBrowserClient(anyString(), anyString(), anyList(), any());
        verify(identity, never()).ensureMembers(anyString());
        verify(identity).configureMfa();
    }

    @Test
    void registersTheBrowserClientOfTheEnvWhereTheConfigHasTheProjectClaimEmpty() throws Exception {
        when(properties.hasProperty(OIDC_PROJECT_CLAIM)).thenReturn(true);
        when(properties.getValue(OIDC_PROJECT_CLAIM)).thenReturn("");
        when(properties.getValue(OAUTH2_CLIENT_ID)).thenReturn("env-client");
        when(properties.getValue(OAUTH2_CLIENT_SECRET)).thenReturn("env-secret");

        new ConfigureUsersMain(users, properties, identity).configureJupyterClient("jupyter.example.org");

        verify(identity).registerBrowserClient(eq("env-client"), eq("env-secret"), anyList(), eq(RedirectStrategy.REPLACE));
    }

    private static final AfonUser MAURO = new AfonUser("mauro", "pw-mauro", "mauro.talevi@emrys.health", "mauro-talevi", "Mauro", "Talevi");
    private static final AfonUser WILL = new AfonUser("will", "pw-will", "will@emrys.health", "will", "Will", "X");

    @Test
    void makesTheAdminUsersOfUsersCsvAndTheClientOfTheUserOutsideAProject() throws Exception {
        when(users.getAdmins()).thenReturn(List.of(MAURO, WILL));
        when(properties.getValue(USER_ID)).thenReturn("will");

        new ConfigureUsersMain(users, properties, identity).configureOidcUsers();

        verify(identity).createUser(any(), eq("polaris"), eq(MAURO));
        verify(identity).createUser(any(), eq("polaris"), eq(WILL));
        verify(identity).createConfidentialClient(any(), eq("polaris"), eq("will"), eq("pw-will"));
        verify(identity).ensureClientPrincipalRole("will", "willPrincipal");
        verify(identity).ensureClientPrincipalRole("root", "service_admin");
    }

    @Test
    void leavesTheUsersOfTheSharedIdentityAloneForAProjectsTre() throws Exception {
        when(users.getAdmins()).thenReturn(List.of(MAURO, WILL));
        when(properties.getValue(USER_ID)).thenReturn("will");
        when(properties.hasProperty(OIDC_PROJECT_CLAIM)).thenReturn(true);
        when(properties.getValue(OIDC_PROJECT_CLAIM)).thenReturn("project");

        new ConfigureUsersMain(users, properties, identity).configureOidcUsers();

        // no user is made or has a password set, and no client is made for the user nor for Polaris, whose admin client is the project's own, made by manage-identity
        verify(identity, never()).createUser(any(), anyString(), any());
        verify(identity, never()).createConfidentialClient(any(), anyString(), eq("will"), anyString());
        verify(identity).createRealm(any(), eq("polaris"));
        verify(identity, never()).createConfidentialClient(any(), anyString(), eq("root"), anyString());
    }

    @Test
    void theAdminClientOfPolarisSignsInAsTheRootPrincipalWhateverItsId() throws Exception {
        when(properties.getValue(POLARIS_ID)).thenReturn("lon-polaris-admin");

        new ConfigureUsersMain(users, properties, identity).configureOidcUsers();

        verify(identity).ensureClientPrincipal("lon-polaris-admin", "root");
    }

    @Test
    void makesNoPolarisPrincipalOfTheAdminsOfUsersCsvForAProjectsTre() throws Exception {
        when(users.getAdmins()).thenReturn(List.of(MAURO, WILL));
        when(properties.hasProperty(OIDC_PROJECT_CLAIM)).thenReturn(true);
        when(properties.getValue(OIDC_PROJECT_CLAIM)).thenReturn("project");

        // it would otherwise reach the Polaris of the TRE, which no endpoint is given for here: the project's own admin client administers it
        assertThat(new ConfigureUsersMain(users, properties, identity).configurePolarisUsers("cvd")).isEmpty();

        verify(users, never()).getAdmins();
        verify(identity).createConfidentialClient(any(), eq("polaris"), eq("root"), eq("s3cret"));
        verify(identity).ensureClientPrincipalRole("root", "service_admin");
        verify(identity, never()).ensureClientPrincipalRole(eq("will"), anyString());
    }

    @Test
    void makesTheAdminUsersWhereTheConfigHasTheProjectClaimEmpty() throws Exception {
        when(users.getAdmins()).thenReturn(List.of(MAURO));
        when(properties.hasProperty(OIDC_PROJECT_CLAIM)).thenReturn(true);
        when(properties.getValue(OIDC_PROJECT_CLAIM)).thenReturn("");

        new ConfigureUsersMain(users, properties, identity).configureOidcUsers();

        verify(identity).createUser(any(), eq("polaris"), eq(MAURO));
    }

    @Test
    void registersOnlyTheBrowserClientForAStackDeployingJupyter() throws Exception {
        when(properties.getValue(OAUTH2_CLIENT_ID)).thenReturn("env-client");
        when(properties.getValue(OAUTH2_CLIENT_SECRET)).thenReturn("env-secret");

        new ConfigureUsersMain(users, properties, identity).registerJupyterClient("jupyter.example.org");

        verify(identity).registerBrowserClient(eq("env-client"), eq("env-secret"), anyList(), eq(RedirectStrategy.REPLACE));
        // the realm's MFA is that of the KeyCloak, configured with its users
        verify(identity, never()).configureMfa();
    }

    @Test
    void syncsTheMembersGroupOfTheBrowserClientToTheMembersOfUsersCsv() throws Exception {
        when(properties.getValue(OAUTH2_CLIENT_ID)).thenReturn("env-client");
        when(users.getMembers()).thenReturn(List.of(MAURO, WILL));
        when(identity.findUser(MAURO.email())).thenReturn(java.util.Optional.of("id-mauro"));
        when(identity.findUser(WILL.email())).thenReturn(java.util.Optional.of("id-will"));

        new ConfigureUsersMain(users, properties, identity).registerJupyterClient("jupyter.example.org");

        verify(identity).ensureMembers("env-client");
        verify(identity).addMember("id-mauro");
        verify(identity).addMember("id-will");
    }

    @Test
    void registersTheBrowserClientWithTheRedirectStrategyOfTheConfig() throws Exception {
        when(properties.getValue(OAUTH2_CLIENT_ID)).thenReturn("env-client");
        when(properties.getValue(OAUTH2_CLIENT_SECRET)).thenReturn("env-secret");
        when(properties.getValue(OIDC_REDIRECT_STRATEGY, "")).thenReturn("merge");

        new ConfigureUsersMain(users, properties, identity).registerJupyterClient("jupyter.example.org");

        verify(identity).registerBrowserClient(eq("env-client"), eq("env-secret"), anyList(), eq(RedirectStrategy.MERGE));
    }

    @Test
    void aRedirectStrategyThatIsNotKnownFailsBeforeAnythingIsRegistered() throws Exception {
        when(properties.getValue(OIDC_REDIRECT_STRATEGY, "")).thenReturn("true");

        assertThatThrownBy(() -> new ConfigureUsersMain(users, properties, identity).registerJupyterClient("jupyter.example.org"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("OIDC_REDIRECT_STRATEGY: A redirect strategy should be 'replace' or 'merge', not 'true'");
        verify(identity, never()).registerBrowserClient(anyString(), anyString(), anyList(), any());
    }
}
