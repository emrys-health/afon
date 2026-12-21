package health.emrys.afon.config;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static health.emrys.afon.config.AfonUser.Role.ADMIN;
import static health.emrys.afon.config.AfonUser.Role.MEMBER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AfonUserRolesTest {

    private static AfonUser user() {
        return AfonUserProvider.createUser("bob", "p5ssw0rd", "bob@example.org", "bob", "Bob", "B");
    }

    @Test
    void aUserOfTheUsersFileIsAnAdminAndAMember() {
        assertThat(user().roles()).containsExactlyInAnyOrder(ADMIN, MEMBER);
        assertThat(user().has(ADMIN)).isTrue();
        assertThat(user().has(MEMBER)).isTrue();
    }

    @Test
    void canBeGivenOnlyTheRolesItIsToHave() {
        AfonUser admin = user().withRoles(ADMIN);
        assertThat(admin.roles()).containsExactly(ADMIN);
        assertThat(admin.has(MEMBER)).isFalse();
        assertThat(admin.username()).isEqualTo("bob");
    }

    @Test
    void hasAtLeastOneRole() {
        assertThatThrownBy(() -> new AfonUser("bob", "p", "w@example.org", "bob", "W", "B", Set.of()))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no role");
    }

    @Test
    void cannotBeGivenNoRoles() {
        assertThatThrownBy(() -> user().withRoles()).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no role");
    }

    @Test
    void hasRolesThatCannotBeChangedAfterwards() {
        assertThatThrownBy(() -> user().roles().remove(ADMIN)).isInstanceOf(UnsupportedOperationException.class);
    }
}
