package health.emrys.afon.ops;

import health.emrys.afon.cdk.DockerImageSigner;
import health.emrys.afon.config.AfonCloud;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DockerImageMainTest {

    @Test
    void printsTheReferenceOfAnImageOfTheImagesFile() {
        assertThat(DockerImageMain.lines(new String[]{"postgres-alpine"})).singleElement().asString().startsWith("AFON_DOCKER_IMAGE=postgres:16-alpine@sha256:");
    }

    @Test
    void listsTheRepositoriesOfTheMirroredImagesWithoutTheRegistryHost() {
        var names = DockerImageMain.repositoryNames(health.emrys.afon.cdk.DockerImages.all(), "123.dkr.ecr.eu-west-2.amazonaws.com/emrys/");

        assertThat(names).contains("emrys/keycloak/keycloak", "emrys/curlimages/curl").doesNotHaveDuplicates()
                         .noneMatch(name -> name.contains("amazonaws.com") || name.startsWith("emryshealth/"));
    }

    @Test
    void recognisesAnEcrByItsHostAndRegion() {
        assertThat(DockerImageMain.ecr("123456789012.dkr.ecr.eu-west-2.amazonaws.com/emrys"))
            .contains(java.util.List.of("123456789012.dkr.ecr.eu-west-2.amazonaws.com", "eu-west-2"));
        assertThat(DockerImageMain.ecr("123456789012.dkr.ecr.eu-west-2.amazonaws.com")).isPresent();
        assertThat(DockerImageMain.ecr("emrys2afonregistry.azurecr.io/afon")).isEmpty();
        assertThat(DockerImageMain.ecr("")).isEmpty();
    }

    @Test
    void logsInToAnAcrOnly() {
        assertThat(DockerImageMain.loginCommand("emrys2afonregistry.azurecr.io/afon"))
            .contains(java.util.List.of("az", "acr", "login", "--name", "emrys2afonregistry"));
        assertThat(DockerImageMain.loginCommand("123.dkr.ecr.eu-west-2.amazonaws.com/emrys")).isEmpty();
        assertThat(DockerImageMain.loginCommand("")).isEmpty();
    }

    @Test
    void recognisesAnArtifactRegistry() {
        assertThat(DockerImageMain.artifactRegistry("europe-west2-docker.pkg.dev/my-project/afon/emrys"))
            .contains("europe-west2-docker.pkg.dev");
        assertThat(DockerImageMain.artifactRegistry("europe-west2-docker.pkg.dev")).isPresent();
        assertThat(DockerImageMain.artifactRegistry("123456789012.dkr.ecr.eu-west-2.amazonaws.com/emrys")).isEmpty();
        assertThat(DockerImageMain.artifactRegistry("")).isEmpty();
        assertThat(DockerImageMain.loginCommand("europe-west2-docker.pkg.dev/my-project/afon")).isEmpty();
    }

    private static String errorsPrintedBy(Runnable action) {
        PrintStream           original = System.err;
        ByteArrayOutputStream printed  = new ByteArrayOutputStream();
        System.setErr(new PrintStream(printed, true, StandardCharsets.UTF_8));
        try {
            action.run();
        } finally {
            System.setErr(original);
        }
        return printed.toString(StandardCharsets.UTF_8);
    }

    @Test
    void printsWhichSignaturesFailedAndHowToSignThem() {
        var checks = List.of(new DockerImageSigner.Verified("polaris", "registry/polaris", "no signature"),
                             new DockerImageSigner.Verified("curl", "registry/curl", null),
                             new DockerImageSigner.Verified("nginx", "registry/nginx", "no signature"));

        assertThat(errorsPrintedBy(() -> DockerImageMain.reportFailedSignatures(checks, AfonCloud.AWS)))
            .contains("Error: The signatures of 2 images failed to verify: polaris, nginx.  Sign them with docker-image --sign --cloud aws");
    }

    @Test
    void printsNoErrorWhenEverySignatureVerifies() {
        var checks = List.of(new DockerImageSigner.Verified("curl", "registry/curl", null));

        assertThat(errorsPrintedBy(() -> DockerImageMain.reportFailedSignatures(checks, AfonCloud.AWS))).doesNotContain("Error:");
    }

    @Test
    void rejectsWrongArgsAndUnknownImages() {
        assertThatThrownBy(() -> DockerImageMain.lines(new String[]{}))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Usage: docker-image <name|--export|--pin");
        assertThatThrownBy(() -> DockerImageMain.lines(new String[]{"nope"}))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown image 'nope'");
    }

    @Test
    void pinPinsTheFileGivenElseThatOfTheConfigDir(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws java.io.IOException {
        var given = DockerImageMain.PinArguments.of(new String[]{"--pin", "--file", "x.yaml", "keycloak", "curl"}, dir.toString());
        assertThat(given.file()).isEqualTo(java.nio.file.Path.of("x.yaml"));
        assertThat(given.names()).containsExactly("keycloak", "curl");
        assertThatThrownBy(() -> DockerImageMain.PinArguments.of(new String[]{"--pin"}, dir.toString()))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("--export");
        var file = java.nio.file.Files.writeString(dir.resolve("docker-images.yaml"), "images: {}");
        assertThat(DockerImageMain.PinArguments.of(new String[]{"--pin"}, dir.toString()).file()).isEqualTo(file);
        assertThatThrownBy(() -> DockerImageMain.PinArguments.of(new String[]{"--pin", "--bogus"}, dir.toString()))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown option --bogus");
    }

    @Test
    void verifyTakesTheReportFileAndPinDoesNot(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        var arguments = DockerImageMain.PinArguments.of(new String[]{"--verify", "--report", "out/verify.md", "keycloak"}, dir.toString(), false);
        assertThat(arguments.report()).isEqualTo(java.nio.file.Path.of("out/verify.md"));
        assertThat(arguments.file()).isNull();
        assertThatThrownBy(() -> DockerImageMain.PinArguments.of(new String[]{"--verify", "--report", "out.txt"}, dir.toString(), false))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("*.json or *.md");
        assertThatThrownBy(() -> DockerImageMain.PinArguments.of(new String[]{"--verify", "--report"}, dir.toString(), false))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("requires a file");
    }

    @Test
    void signTakesTheCloudGivenElseTheDefaultAndNames() {
        var given = DockerImageMain.SignArguments.of(new String[]{"--sign", "--cloud", "azure", "keycloak"}, "");
        assertThat(given.cloud()).isEqualTo(health.emrys.afon.config.AfonCloud.AZURE);
        assertThat(given.names()).containsExactly("keycloak");
        assertThat(DockerImageMain.SignArguments.of(new String[]{"--sign"}, "gcp").cloud()).isEqualTo(health.emrys.afon.config.AfonCloud.GCP);
        assertThatThrownBy(() -> DockerImageMain.SignArguments.of(new String[]{"--sign"}, "ALL"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("one cloud");
        assertThatThrownBy(() -> DockerImageMain.SignArguments.of(new String[]{"--sign", "--cloud", "mars"}, ""))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown cloud 'mars'");
        assertThatThrownBy(() -> DockerImageMain.SignArguments.of(new String[]{"--sign", "--bogus"}, "aws"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown option --bogus");
    }

    @Test
    void publicKeyTakesTheCloudAndNoImageNames() {
        assertThat(DockerImageMain.SignArguments.of(new String[]{"--public-key", "--cloud", "gcp"}, "", false).cloud())
            .isEqualTo(health.emrys.afon.config.AfonCloud.GCP);
        assertThatThrownBy(() -> DockerImageMain.SignArguments.of(new String[]{"--public-key", "keycloak"}, "aws", false))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("takes no image names");
        assertThatThrownBy(() -> DockerImageMain.SignArguments.of(new String[]{"--public-key", "--bogus"}, "aws", false))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("usage: docker-image --public-key [--cloud <cloud>]");
    }

    @Test
    void signTakesTheFileToRecordItsResultIn() {
        var arguments = DockerImageMain.SignArguments.of(new String[]{"--sign", "--report", "out/sign.md", "keycloak"}, "aws");
        assertThat(arguments.report()).isEqualTo(java.nio.file.Path.of("out/sign.md"));
        assertThat(arguments.names()).containsExactly("keycloak");
        assertThat(DockerImageMain.SignArguments.of(new String[]{"--sign"}, "aws").report()).isNull();
        assertThatThrownBy(() -> DockerImageMain.SignArguments.of(new String[]{"--sign", "--report", "out.txt"}, "aws"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("*.json or *.md");
        assertThatThrownBy(() -> DockerImageMain.SignArguments.of(new String[]{"--sign", "--report"}, "aws"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("requires a file");
        assertThatThrownBy(() -> DockerImageMain.SignArguments.of(new String[]{"--public-key", "--report", "x.md"}, "aws", false))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown option --report");
    }
}
