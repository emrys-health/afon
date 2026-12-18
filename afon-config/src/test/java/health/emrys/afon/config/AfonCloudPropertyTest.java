package health.emrys.afon.config;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static health.emrys.afon.config.AfonCloud.AWS;
import static health.emrys.afon.config.AfonCloud.AZURE;
import static health.emrys.afon.config.AfonCloud.GCP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AfonCloudPropertyTest {

    static class Constants {
        public static final String AWS_POLARIS_DOMAIN_NAME  = "aws.polaris.example";
        public static final String AZURE_POLARIS_DOMAIN_NAME = "azure.polaris.example";
        public static final String OIDC_DOMAIN_NAME = "oauth.example";
        public static final String OIDC_ISSUER_URL = "https://[OIDC_DOMAIN_NAME]/realms/polaris";
        public static final String AWS_OIDC_DOMAIN_NAME = "aws.oauth.example";
        public static final String AZURE_OIDC_DOMAIN_NAME = " ";
    }

    private final AfonPropertyProvider properties = new ConstantsPropertyProvider(Constants.class);

    @Test
    void resolvesPropertyOfCloudByConvention() {
        assertThat(AfonCloudProperty.POLARIS_DOMAIN_NAME.forCloud(AWS)).contains(AfonProperty.AWS_POLARIS_DOMAIN_NAME);
        assertThat(AfonCloudProperty.POLARIS_DOMAIN_NAME.forCloud(AZURE)).contains(AfonProperty.AZURE_POLARIS_DOMAIN_NAME);
        assertThat(AfonCloudProperty.POLARIS_DOMAIN_NAME.forCloud(GCP)).contains(AfonProperty.GCP_POLARIS_DOMAIN_NAME);
    }

    @Test
    void oidcDomainIsThatOfTheCloudWhenSetElseTheCloudNeutralOne() {
        assertThat(properties.getOidcDomainProperty(AWS)).isEqualTo(AfonProperty.AWS_OIDC_DOMAIN_NAME);
        assertThat(properties.getOidcDomainName(AWS)).isEqualTo("aws.oauth.example");
        // blank, and not declared
        assertThat(properties.getOidcDomainProperty(AZURE)).isEqualTo(AfonProperty.OIDC_DOMAIN_NAME);
        assertThat(properties.getOidcDomainName(AZURE)).isEqualTo("oauth.example");
        assertThat(properties.getOidcDomainName(GCP)).isEqualTo("oauth.example");
    }

    @Test
    void oidcIssuerFollowsTheDomainOfTheCloud() {
        assertThat(properties.getOidcIssuerUrl(AWS)).isEqualTo("https://aws.oauth.example/realms/polaris");
        assertThat(properties.getOidcIssuerUrl(GCP)).isEqualTo("https://oauth.example/realms/polaris");
    }

    @Test
    void oidcIssuerMustBeAtTheDomainOfTheCloud() {
        AfonPropertyProvider mismatched = new ConstantsPropertyProvider(Mismatched.class);
        assertThatThrownBy(() -> mismatched.getOidcIssuerUrl(AWS))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("is at oauth.example, not at its OIDC domain name aws.oauth.example");
    }

    @Test
    void oidcIssuerHostIsComparedToTheDomainIgnoringCase() {
        AfonPropertyProvider mixedCase = new ConstantsPropertyProvider(MixedCase.class);
        assertThat(mixedCase.getOidcIssuerUrl(GCP)).isEqualTo("https://OAuth.Example/realms/polaris");
    }

    static class MixedCase {
        public static final String OIDC_DOMAIN_NAME = "oauth.example";
        public static final String OIDC_ISSUER_URL = "https://OAuth.Example/realms/polaris";
    }

    static class Mismatched {
        public static final String OIDC_DOMAIN_NAME = "oauth.example";
        public static final String OIDC_ISSUER_URL = "https://oauth.example/realms/polaris";
        public static final String AWS_OIDC_DOMAIN_NAME = "aws.oauth.example";
    }

    @Test
    void hasThePropertyOfEveryCloud() {
        for (AfonCloudProperty property : AfonCloudProperty.values()) {
            for (AfonCloud cloud : AfonCloud.values()) {
                if (property == AfonCloudProperty.CLUSTER_ADMINS && cloud == GCP) {
                    // access to a GKE cluster is the IAM of the project, not something the stack grants
                    assertThat(property.forCloud(cloud)).as(property + " of " + cloud).isEmpty();
                    continue;
                }
                assertThat(property.forCloud(cloud)).as(property + " of " + cloud).isPresent();
            }
        }
    }

    @Test
    void readsValueOfCloud() {
        assertThat(properties.getCloudValue(AWS, AfonCloudProperty.POLARIS_DOMAIN_NAME)).isEqualTo("aws.polaris.example");
        assertThat(properties.getCloudValue(AZURE, AfonCloudProperty.POLARIS_DOMAIN_NAME)).isEqualTo("azure.polaris.example");
    }

    @Test
    void cannotReadValueOfCloudNotDeclaredOrNotSet() {
        assertThatThrownBy(() -> properties.getCloudValue(GCP, AfonCloudProperty.POLARIS_DOMAIN_NAME))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void defaultsValueOfCloudNotDeclaredOrNotSet() {
        assertThat(properties.getCloudValue(AWS, AfonCloudProperty.POLARIS_DOMAIN_NAME, "default")).isEqualTo("aws.polaris.example");
        assertThat(properties.getCloudValue(GCP, AfonCloudProperty.POLARIS_LOG_BUCKET, "default")).isEqualTo("default");
        assertThat(properties.getCloudValue(GCP, AfonCloudProperty.POLARIS_DOMAIN_NAME, "default")).isEqualTo("default");
    }

    @Test
    void everyCloudPropertyIsDeclaredByAtLeastOneCloud() {
        // guards against drift: renaming an AfonCloudProperty without the AfonProperty of its clouds (or vice versa) leaves it resolving to none
        for (AfonCloudProperty cloudProperty : AfonCloudProperty.values()) {
            assertThat(Arrays.stream(AfonCloud.values()).map(cloudProperty::forCloud).flatMap(java.util.Optional::stream))
                .as("AfonProperty declared for the cloud-agnostic name %s", cloudProperty)
                .isNotEmpty();
        }
    }
}
