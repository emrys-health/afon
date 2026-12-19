package health.emrys.afon.portal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class StacksTest {

    @TempDir
    Path home;

    @TempDir
    Path elsewhere;

    private Stacks stacks() {
        return new Stacks(new PortalSettings(home, home.resolve("cli/afon-cli.sh"), "token"));
    }

    @Test
    void listsTheStacksOfACdktfDirLinkedFromElsewhere() throws Exception {
        Files.writeString(elsewhere.resolve("terraform.azure-lab.tfstate"), "{}");
        Files.createSymbolicLink(home.resolve("cdktf"), elsewhere);

        assertThat(stacks().list()).singleElement().satisfies(stack -> {
            assertThat(stack.id()).isEqualTo("azure-lab");
            assertThat(stack.env()).isNull();
            assertThat(stack.current()).isTrue();
        });
    }

    @Test
    void listsTheEnvsWithOrWithoutStacksAndTheCurrentOne() throws Exception {
        Path dev = Files.createDirectory(home.resolve("cdktf-dev"));
        Files.createDirectory(home.resolve("cdktf-qa"));
        Files.createSymbolicLink(home.resolve("cdktf"), dev);

        assertThat(stacks().envs()).containsExactly(new Stacks.Env("dev", true), new Stacks.Env("qa", false));
    }

    @Test
    void linksToTheServicesOfAStackByTheDomainsOfTheConfigOfItsEnv() throws Exception {
        Path dev = Files.createDirectory(home.resolve("cdktf-dev"));
        Files.writeString(dev.resolve("terraform.aws-full.tfstate"), "{}");
        Path config = Files.createDirectory(home.resolve("config-dev"));
        Files.writeString(config.resolve("afon.properties"), "ENV_NAME=dev\n");
        Files.writeString(config.resolve("afon-aws.properties"), "AWS_JUPYTER_DOMAIN_NAME=hub.${ENV_NAME}.example.org\nAWS_OIDC_DOMAIN_NAME=oidc.example.org\n");

        assertThat(stacks().list()).singleElement().satisfies(stack -> {
            assertThat(stack.links()).extracting(Links.Link::label).containsExactly("JupyterHub", "Keycloak admin");
            assertThat(stack.links().get(0).url()).isEqualTo("https://hub.dev.example.org");
            assertThat(stack.commands().validate()).endsWith("--env dev manage-stack validate aws-full");
        });
    }

    @Test
    void listsTheStacksOfTheEnvSwitchedToOnce() throws Exception {
        Path dev = Files.createDirectory(home.resolve("cdktf-dev"));
        Files.writeString(dev.resolve("terraform.azure-lab.tfstate"), "{}");
        Files.createSymbolicLink(home.resolve("cdktf"), dev);

        assertThat(stacks().list()).singleElement().satisfies(stack -> assertThat(stack.env()).isEqualTo("dev"));
    }
}
