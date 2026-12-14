package health.emrys.afon.cdk.configs;

import health.emrys.afon.config.ConstantsPropertyProvider;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ProjectTrustTest {

    public static class Tre {
        public static final String OIDC_AUDIENCE = "xyz-2026-0001-tre";
        public static final String OIDC_ACR      = "mfa";
        public static final String PROJECT_ID    = "xyz-2026-0001";
    }

    public static class DataProvider {
        public static final String OIDC_AUDIENCE = "dp-audience";
        public static final String OIDC_ACR      = "mfa";
    }

    /** As the template of the config has them: the keys of a project's, empty. */
    public static class Template {
        public static final String OIDC_AUDIENCE = "";
        public static final String OIDC_ACR      = " ";
        public static final String PROJECT_ID    = "";
    }

    public static class AudienceOnly {
        public static final String OIDC_AUDIENCE = "xyz-2026-0001-tre";
    }

    public static class None {
    }

    @Test
    void aTresTrustNamesItsProject() {
        assertThat(ProjectTrust.of(new ConstantsPropertyProvider(Tre.class)))
            .contains(new ProjectTrust("xyz-2026-0001-tre", "mfa", "xyz-2026-0001"));
    }

    @Test
    void aDataProvidersTrustNamesNoProject() {
        assertThat(ProjectTrust.of(new ConstantsPropertyProvider(DataProvider.class)))
            .contains(new ProjectTrust("dp-audience", "mfa", null));
    }

    @Test
    void aStackWithoutBothAnAudienceAndAnAcrHasNoTrust() {
        assertThat(ProjectTrust.of(new ConstantsPropertyProvider(Template.class))).isEmpty();
        assertThat(ProjectTrust.of(new ConstantsPropertyProvider(AudienceOnly.class))).isEmpty();
        assertThat(ProjectTrust.of(new ConstantsPropertyProvider(None.class))).isEmpty();
    }
}
