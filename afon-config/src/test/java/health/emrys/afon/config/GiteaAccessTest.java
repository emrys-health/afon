package health.emrys.afon.config;

import org.junit.jupiter.api.Test;

import static health.emrys.afon.config.AfonProperty.GITEA_ACCESS;
import static health.emrys.afon.config.AfonProperty.PROJECT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GiteaAccessTest {

    private final AfonPropertyProvider properties = mock(AfonPropertyProvider.class);

    private void has(String project, String access) {
        when(properties.hasProperty(PROJECT_ID)).thenReturn(!project.isEmpty());
        when(properties.getValue(PROJECT_ID)).thenReturn(project);
        when(properties.hasProperty(GITEA_ACCESS)).thenReturn(access != null);
        when(properties.getValue(GITEA_ACCESS)).thenReturn(access);
    }

    @Test
    void defaultsToTheTokenInEitherMode() {
        has("xyz-yyyy-nnnn", null);
        assertThat(GiteaAccess.of(properties)).isEqualTo(GiteaAccess.TOKEN);

        has("", " ");
        assertThat(GiteaAccess.of(properties)).isEqualTo(GiteaAccess.TOKEN);
    }

    @Test
    void takesTheModeThatTheStackCanHave() {
        has("xyz-yyyy-nnnn", "OIDC");
        assertThat(GiteaAccess.of(properties)).isEqualTo(GiteaAccess.OIDC);

        has("", "password");
        assertThat(GiteaAccess.of(properties)).isEqualTo(GiteaAccess.PASSWORD);
    }

    @Test
    void takesTheTokenInEitherMode() {
        has("", "Token");
        assertThat(GiteaAccess.of(properties)).isEqualTo(GiteaAccess.TOKEN);

        has("xyz-yyyy-nnnn", "token");
        assertThat(GiteaAccess.of(properties)).isEqualTo(GiteaAccess.TOKEN);
    }

    @Test
    void servesGiteaOnlyWithTheIdentity() {
        assertThat(GiteaAccess.OIDC.isServed()).isTrue();
        assertThat(GiteaAccess.TOKEN.isServed()).isFalse();
        assertThat(GiteaAccess.PASSWORD.isServed()).isFalse();
    }

    @Test
    void refusesWhatTheModeCannotHave() {
        has("xyz-yyyy-nnnn", "password");
        assertThatThrownBy(() -> GiteaAccess.of(properties)).isInstanceOf(IllegalStateException.class).hasMessageContaining("no password");

        has("", "oidc");
        assertThatThrownBy(() -> GiteaAccess.of(properties)).isInstanceOf(IllegalStateException.class).hasMessageContaining("project stack");

        has("", "ssh");
        assertThatThrownBy(() -> GiteaAccess.of(properties)).isInstanceOf(IllegalStateException.class).hasMessageContaining("oidc, token or password");
    }
}
