package health.emrys.afon.cdk.hcl;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HclKeywordsTest {

    @Test
    void unquotesTheKeywordsOfAProvisioner() {
        assertThat(HclKeywords.unquote("when = \"destroy\"\non_failure = \"continue\"\nname = \"destroy\"\n"))
            .isEqualTo("when = destroy\non_failure = continue\nname = \"destroy\"\n");
    }

    @Test
    void unquotesTheProviderOfAResourceOnly() {
        assertThat(HclKeywords.unquote("resource \"helm_release\" \"a\" {\nprovider = \"helm\"\ndata = {\nprovider = \"aws\"\n}\n}\nlocals {\nprovider = \"x\"\n}\n"))
            .isEqualTo("resource \"helm_release\" \"a\" {\nprovider = helm\ndata = {\nprovider = \"aws\"\n}\n}\nlocals {\nprovider = \"x\"\n}\n");
    }

    @Test
    void leavesTheAttributesWhoseNameEndsAsAKeywordDoes() {
        String hcl = "resource \"google_container_cluster\" \"a\" {\ndatapath_provider = \"ADVANCED_DATAPATH\"\nsomewhen = \"create\"\n}\n";

        assertThat(HclKeywords.unquote(hcl)).isEqualTo(hcl);
    }

    @Test
    void readsLongStrings() {
        String hcl = "resource \"helm_release\" \"a\" {\nvalues = [\"" + "{\\\"a\\\":1}".repeat(100_000) + "\"]\nprovider = \"helm\"\n}\n";

        assertThat(HclKeywords.unquote(hcl)).endsWith("\nprovider = helm\n}\n");
    }

    @Test
    void unquotesTheAttributesOfAnIgnoreChanges() {
        assertThat(HclKeywords.unquote("ignore_changes = [\n\"secondary_ip_range\",\n\"node_config[0].labels\",\n]\nname = \"x\"\n"))
            .isEqualTo("ignore_changes = [\nsecondary_ip_range,\nnode_config[0].labels,\n]\nname = \"x\"\n");
    }

    @Test
    void unquotesTheReferencesOfADependsOn() {
        assertThat(HclKeywords.unquote("depends_on = [\n\"aws_vpc.eks_1\",\n]\nhosts = [\"a.example.com\"]\ndepends_on = [\"data.aws_x.y\"]\n"))
            .isEqualTo("depends_on = [\naws_vpc.eks_1,\n]\nhosts = [\"a.example.com\"]\ndepends_on = [data.aws_x.y]\n");
    }
}
