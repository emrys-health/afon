package health.emrys.afon.ops.config;

import health.emrys.afon.cdk.StackComponents;
import health.emrys.afon.cdk.StackDefinitions;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.StackComponentId;
import health.emrys.afon.config.StackId;
import health.emrys.afon.config.annotations.PropertyInfo;
import health.emrys.afon.ops.config.ConfigValidator.Result;
import health.emrys.afon.ops.config.ConfigValidator.Severity;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ConfigValidatorTest {

    private static final Path TEMPLATES = Path.of("../templates/config");

    private static String stacks;

    @TempDir
    Path configDir;

    @BeforeAll
    static void useBundledStacks() {
        stacks = System.setProperty(StackDefinitions.STACKS_PROPERTY, StackDefinitions.BUNDLED);
    }

    @AfterAll
    static void restoreStacks() {
        if (stacks == null) {
            System.clearProperty(StackDefinitions.STACKS_PROPERTY);
        } else {
            System.setProperty(StackDefinitions.STACKS_PROPERTY, stacks);
        }
    }

    @BeforeEach
    void copyTemplates() throws IOException {
        try (Stream<Path> files = Files.list(TEMPLATES)) {
            for (Path file : files.toList()) {
                Files.copy(file, configDir.resolve(file.getFileName()));
            }
        }
    }

    @Test
    void templatesHaveNoErrorsNorUnknownProperties() {
        List<Result> results = validate(null);

        assertThat(results).noneMatch(result -> result.severity() == Severity.ERROR);
        assertThat(results).noneMatch(result -> result.message().startsWith("Unknown property"));
    }

    @Test
    void templateKeysAreInTheFileOfTheirProperty() throws IOException {
        try (Stream<Path> files = Files.list(TEMPLATES)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".properties")
                                                  && !path.getFileName().toString().startsWith("catalogs")).toList()) {
                Properties properties = new Properties();
                try (Reader reader = Files.newBufferedReader(file)) {
                    properties.load(reader);
                }
                for (String name : properties.stringPropertyNames()) {
                    assertThat(ConfigValidator.fileOf(AfonProperty.valueOf(name))).as(name).isEqualTo(file.getFileName().toString());
                }
            }
        }
    }

    @Test
    void everyPropertyIsDescribed() {
        for (AfonProperty property : AfonProperty.values()) {
            assertThat(property.info()).as(property.getName()).isNotNull();
        }
    }

    /**
     * A property is required by every stack, by some components, or is optional: what is only of an optional one is not set on the others.
     */
    @Test
    void annotationsDoNotContradictEachOther() {
        for (AfonProperty property : AfonProperty.values()) {
            PropertyInfo info = property.info();
            if (info.required()) {
                assertThat(property.requiredBy()).as(property + " is required, so has no @RequiredBy").isEmpty();
            }
            if (info.required() || !property.requiredBy().isEmpty()) {
                assertThat(info.usedBy()).as(property + " is not optional, so has no usedBy").isEmpty();
                assertThat(info.report()).as(property + " is not optional, so has no report = false").isTrue();
            }
        }
    }

    @Test
    void everyComponentIdIsRegistered() {
        assertThat(StackComponents.names())
            .containsExactlyInAnyOrderElementsOf(Arrays.stream(StackComponentId.values()).map(StackComponentId::toString).toList());
    }

    @Test
    void missingMandatoryIsAnErrorForAStackAndOnlyAWarningWithout() {
        assertThat(validate("aws-polaris")).anyMatch(result -> is(result, Severity.ERROR, "POLARIS_SECRET is not set"));
        assertThat(validate(null))
            .anyMatch(result -> is(result, Severity.WARNING, "POLARIS_SECRET is not set"))
            .noneMatch(result -> result.severity() == Severity.ERROR);
    }

    @Test
    void blankIsNotSet() throws IOException {
        append("secret.properties", "POLARIS_SECRET=   ");

        assertThat(validate("aws-polaris")).anyMatch(result -> is(result, Severity.ERROR, "POLARIS_SECRET is not set"));
    }

    @Test
    void onlyWhatTheStackNeedsIsMandatory() {
        assertThat(validate("aws-keycloak")).noneMatch(result -> result.message().startsWith("POLARIS_SECRET"));
    }

    @Test
    void workloadIdentityNeedsNoAppSecret() throws IOException {
        assertThat(validate("azure-polaris")).anyMatch(result -> is(result, Severity.ERROR, "AZURE_APP_SECRET is not set"));

        append("secret-azure.properties", "AZURE_WORKLOAD_IDENTITY=true");

        assertThat(validate("azure-polaris")).noneMatch(result -> result.message().startsWith("AZURE_APP_SECRET"));
    }

    @Test
    void unsetOptionalIsReported() {
        assertThat(validate("aws-full"))
            .anyMatch(result -> is(result, Severity.OPTIONAL, "DNS_WAIT_TIMEOUT: how long to wait for DNS (default: 20m)"))
            .noneMatch(result -> result.message().startsWith("PROJECT_ID"));
    }

    @Test
    void unknownPropertyIsAWarningUnlessReferredTo() throws IOException {
        append("afon.properties", "NOT_A_PROPERTY=x\nMY_DOMAIN=example.org\nOIDC_DOMAIN_NAME=${MY_DOMAIN}");

        assertThat(validate(null))
            .anyMatch(result -> is(result, Severity.WARNING, "Unknown property NOT_A_PROPERTY"))
            .noneMatch(result -> result.message().equals("Unknown property MY_DOMAIN"));
    }

    @Test
    void storageAccountIsSpecificToTheEnv() throws IOException {
        append("afon.properties", "ENV_NAME=dev");
        assertThat(validate("azure-polaris")).noneMatch(result -> result.message().startsWith("AZURE_STORAGE_ACCOUNT"));

        append("afon-azure.properties", "AZURE_STORAGE_ACCOUNT=shared-account");

        assertThat(validate("azure-polaris"))
            .anyMatch(result -> result.message().contains("should be specific to the env"))
            .anyMatch(result -> result.message().contains("3 to 24 lowercase letters and digits"));
    }

    @Test
    void sharedBucketIsAnError() throws IOException {
        append("catalogs-aws.properties", "AWS_BUCKET_NAME_aws_trino=${ENV_NAME}-afon-bucket");

        assertThat(validate(null)).anyMatch(result -> is(result, Severity.ERROR, "Shared bucket -afon-bucket: catalogs aws,aws_trino"));
    }

    @Test
    void missingFileIsAnError() throws IOException {
        Files.delete(configDir.resolve("users.csv"));

        assertThat(validate(null)).contains(new Result(Severity.ERROR, "users.csv", "Missing file"));
    }

    private List<Result> validate(String stack) {
        return new ConfigValidator(configDir).validate(Arrays.asList(AfonCloud.values()),
                                                       stack == null ? null : StackId.parse(stack));
    }

    private static boolean is(Result result, Severity severity, String start) {
        return result.severity() == severity && result.message().startsWith(start);
    }

    private void append(String file, String lines) throws IOException {
        Path path = configDir.resolve(file);
        Files.writeString(path, Files.readString(path) + "\n" + lines + "\n");
    }
}
