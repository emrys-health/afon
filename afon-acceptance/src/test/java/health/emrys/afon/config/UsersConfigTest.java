package health.emrys.afon.config;

import org.junit.Test;

import static health.emrys.afon.security.keycloak.KeyCloakProvider.MIN_PASSWORD_LENGTH;
import static org.assertj.core.api.Assertions.assertThat;

public class UsersConfigTest {

    public static final int MIN_PASSWORD_SIZE = Math.max(8, MIN_PASSWORD_LENGTH); // 8 = Gitea's minimum

    @Test
    public void passwordLengthsForGitea() {
        new FileUserProvider()
            .getUsers()
            .stream()
            .forEach(u ->
                         assertThat(u.password().length())
                             .as(u.username() + " has a password of length >= " + MIN_PASSWORD_SIZE)
                             .isGreaterThanOrEqualTo(MIN_PASSWORD_SIZE)
            );
    }

    @Test
    public void keycloakPasswordSize() {
        FilePropertyProvider properties       = new FilePropertyProvider();
        String               keycloakPassword = properties.getValue(AfonProperty.KEYCLOAK_BOOTSTRAP_ADMIN_PASSWORD);
        assertThat(keycloakPassword.length()).isGreaterThanOrEqualTo(MIN_PASSWORD_SIZE);;
    }

}
