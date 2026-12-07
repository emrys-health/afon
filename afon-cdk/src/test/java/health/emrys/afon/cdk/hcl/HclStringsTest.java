package health.emrys.afon.cdk.hcl;

import org.junit.jupiter.api.Test;

import static health.emrys.afon.cdk.hcl.HclStrings.escapeLineBreaks;
import static org.assertj.core.api.Assertions.assertThat;

class HclStringsTest {

    @Test
    void escapesTheLineBreaksOfAQuotedString() {
        assertThat(escapeLineBreaks("command = \"echo \\\"a\\\"\n  echo $${b}\n\"\nwhen = \"destroy\"\n"))
            .isEqualTo("command = \"echo \\\"a\\\"\\n  echo $${b}\\n\"\nwhen = \"destroy\"\n");
    }

    @Test
    void leavesHeredocsAndCommentsAsTheyAre() {
        String hcl = "# a \"comment\npolicy = <<EOF\n{\"a\":\n\"b\"}\nEOF\nname = \"x\"\n";

        assertThat(escapeLineBreaks(hcl)).isEqualTo(hcl);
    }

    @Test
    void readsTheStringsOfAnInterpolation() {
        assertThat(escapeLineBreaks("url = \"${replace(x, \"https://\", \"\")}\na\"\n"))
            .isEqualTo("url = \"${replace(x, \"https://\", \"\")}\\na\"\n");
    }
}
