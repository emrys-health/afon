package health.emrys.afon.cdk.azure;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The object ids of the names in {@code AZURE_CLUSTER_ADMINS}, with an {@code az} that answers from a table, so that nothing reaches Azure. */
class AzurePrincipalsTest {

    private static final String ID_1 = "11111111-1111-1111-1111-111111111111";
    private static final String ID_2 = "22222222-2222-2222-2222-222222222222";

    private final List<String> calls = new ArrayList<>();

    /** An az that answers each command, as the arguments joined by spaces up to the {@code --query}, with the output in the table, else fails. */
    private AzurePrincipals.Az az(Map<String, String> answers) {
        return arguments -> {
            String command = String.join(" ", arguments);
            calls.add(command);
            return answers.entrySet().stream().filter(e -> command.startsWith(e.getKey())).map(Map.Entry::getValue).findFirst().map(Optional::of).orElse(Optional.empty());
        };
    }

    @Test
    void takesAnObjectIdAsItIsWithoutLookingItUp() {
        assertThat(AzurePrincipals.objectIds(List.of(ID_1.toUpperCase(), ID_1), az(Map.of()))).containsExactly(ID_1);
        assertThat(calls).isEmpty();
    }

    @Test
    void findsAUserByItsUserPrincipalName() {
        assertThat(AzurePrincipals.objectIds(List.of("phillip@emrys.health"), az(Map.of("ad user show --id phillip@emrys.health", ID_1 + "\n")))).containsExactly(ID_1);
    }

    @Test
    void findsAGuestByItsEmailIfNoUserHasThatUserPrincipalName() {
        assertThat(AzurePrincipals.objectIds(List.of("guest@example.com"), az(Map.of("ad user list --filter mail eq 'guest@example.com'", ID_2 + "\n"))))
            .containsExactly(ID_2);
    }

    @Test
    void refusesAnEmailOfMoreThanOneUser() {
        assertThatThrownBy(() -> AzurePrincipals.objectIds(List.of("guest@example.com"), az(Map.of("ad user list", ID_1 + "\n" + ID_2 + "\n"))))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("the email of more than one user");
    }

    @Test
    void findsAServicePrincipalByItsClientId() {
        assertThat(AzurePrincipals.objectIds(List.of("deployer-app"), az(Map.of("ad sp show --id deployer-app", ID_2)))).containsExactly(ID_2);
    }

    @Test
    void findsAGroupByItsDisplayNameAfterTheOthers() {
        assertThat(AzurePrincipals.objectIds(List.of("platform team"), az(Map.of("ad group list --display-name platform team", ID_1)))).containsExactly(ID_1);
        assertThat(calls).containsExactly("ad user show --id platform team --query id -o tsv", "ad sp show --id platform team --query id -o tsv",
                                          "ad group list --display-name platform team --query [].id -o tsv");
    }

    @Test
    void refusesADisplayNameOfMoreThanOneGroup() {
        assertThatThrownBy(() -> AzurePrincipals.objectIds(List.of("team"), az(Map.of("ad group list", ID_1 + "\n" + ID_2))))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("the display name of more than one group");
    }

    @Test
    void refusesANameOfNone() {
        assertThatThrownBy(() -> AzurePrincipals.objectIds(List.of("nobody"), az(Map.of())))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("AZURE_CLUSTER_ADMINS has 'nobody', which is not a user, group or service principal");
    }

    @Test
    void listsAnObjectIdOnceWhateverItWasNamedBy() {
        assertThat(AzurePrincipals.objectIds(List.of("a@example.com", ID_1), az(Map.of("ad user show --id a@example.com", ID_1)))).containsExactly(ID_1);
    }
}
