package health.emrys.afon.config;

import org.junit.jupiter.api.Test;

import static health.emrys.afon.config.AfonProperty.OIDC_PROJECT_CLAIM;
import static health.emrys.afon.config.AfonProperty.PROJECT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MemberClaimTest {

    private final AfonPropertyProvider properties = mock(AfonPropertyProvider.class);

    private void has(String projectStack, String claim) {
        when(properties.getValue(PROJECT_ID, "")).thenReturn(projectStack);
        when(properties.getValue(OIDC_PROJECT_CLAIM, "")).thenReturn(claim);
    }

    @Test
    void isTheMemberRoleOutsideAProject() {
        has("", "");

        assertThat(MemberClaim.of(properties)).isEqualTo(new MemberClaim("afon_roles", "member"));
    }

    @Test
    void isTheProjectStackInItsClaimForAProjectsTre() {
        has("xyz-yyyy-nnnn", "study");

        assertThat(MemberClaim.of(properties)).isEqualTo(new MemberClaim("study", "xyz-yyyy-nnnn"));
    }

    @Test
    void defaultsTheProjectClaim() {
        has("xyz-yyyy-nnnn", " ");

        assertThat(MemberClaim.of(properties).claim()).isEqualTo("project");
    }
}
