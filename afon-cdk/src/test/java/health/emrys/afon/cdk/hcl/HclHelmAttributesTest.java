package health.emrys.afon.cdk.hcl;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HclHelmAttributesTest {

    @Test
    void writesTheBlocksOfTheHelmProviderAsAttributes() {
        assertThat(HclHelmAttributes.apply("provider \"helm\" {\nkubernetes {\nexec {\n}\n}\n}\nprovider \"kubernetes\" {\nexec {\n}\n}\n"))
            .isEqualTo("provider \"helm\" {\nkubernetes = {\nexec = {\n}\n}\n}\nprovider \"kubernetes\" {\nexec {\n}\n}\n");
    }

    @Test
    void gathersTheSetsOfEachReleaseInAList() {
        assertThat(HclHelmAttributes.apply("resource \"helm_release\" \"a\" {\nset {\nname = \"x\"\n}\nchart = \"c\"\nset {\nname = \"y\"\n}\n}\n"
                                           + "resource \"helm_release\" \"b\" {\nset {\nname = \"z\"\n}\n}\n"))
            .isEqualTo("resource \"helm_release\" \"a\" {\nset = [\n{\nname = \"x\"\n},\n{\nname = \"y\"\n},\n]\nchart = \"c\"\n}\n"
                       + "resource \"helm_release\" \"b\" {\nset = [\n{\nname = \"z\"\n},\n]\n}\n");
    }
}
