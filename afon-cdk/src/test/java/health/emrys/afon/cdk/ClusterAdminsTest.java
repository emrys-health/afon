package health.emrys.afon.cdk;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ClusterAdminsTest {

    @Test
    void listsTheEntriesSeparatedByCommasWithoutBlanksOrRepeats() {
        assertThat(ClusterAdmins.parse(" platform team, someone@example.com ,,platform team")).containsExactly("platform team", "someone@example.com");
    }

    @Test
    void hasNoneForABlankOrMissingValue() {
        assertThat(ClusterAdmins.parse("")).isEmpty();
        assertThat(ClusterAdmins.parse("  ,  ")).isEmpty();
        assertThat(ClusterAdmins.parse(null)).isEmpty();
    }

    @Test
    void makesAResourceIdOfLettersDigitsHyphensAndUnderscores() {
        assertThat(ClusterAdmins.resourceId("123456789012:role/AWSReservedSSO_Admin_1234")).isEqualTo("123456789012-role-AWSReservedSSO_Admin_1234");
    }
}
