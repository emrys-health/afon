package health.emrys.afon.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretFilesTest {

    private static final String STORED = "SECRETS_STORE_ENABLED=true\n";

    @TempDir
    Path config;

    private final List<List<String>> commands = new ArrayList<>();

    private final Map<String, String> store = new HashMap<>();

    /** A store which at first has the common secrets only */
    private final SecretFiles files = new SecretFiles((command, input) -> {
        commands.add(command);
        int    id   = Math.max(command.indexOf("--secret-id"), command.indexOf("--name"));
        String name = command.get(id + 1);
        if (command.contains("create-secret")) {
            store.put(name, new String(input, UTF_8));
            return new byte[0];
        }
        if (name.endsWith("/secret.properties")) {
            store.putIfAbsent(name, "POLARIS_ID=stored\n");
        }
        if (!store.containsKey(name)) {
            throw new IOException("aws failed: An error occurred (ResourceNotFoundException)");
        }
        if (command.contains("put-secret-value")) {
            store.put(name, new String(input, UTF_8));
        }
        return store.get(name).getBytes(UTF_8);
    });

    private String previousCloud;

    @BeforeEach
    void runOnACloud() {
        previousCloud = System.setProperty(ConfigUtils.AFON_CLOUD_PROPERTY, "aws");
    }

    @AfterEach
    void restoreTheCloud() {
        if (previousCloud == null) {
            System.clearProperty(ConfigUtils.AFON_CLOUD_PROPERTY);
        } else {
            System.setProperty(ConfigUtils.AFON_CLOUD_PROPERTY, previousCloud);
        }
    }

    private Path secrets(String env, String properties) throws IOException {
        Files.writeString(config.resolve("afon.properties"), "ENV_NAME=" + env + "\n" + properties);
        return config.resolve("secret.properties");
    }

    @Test
    void shouldReadEachFileFromItsCloudForARunOverEveryCloud() throws IOException {
        System.setProperty(ConfigUtils.AFON_CLOUD_PROPERTY, ConfigUtils.CLOUD_ALL);
        Path file = secrets("every", STORED + "AWS_REGION=eu-west-2\nGCP_PROJECT_ID=p\n");
        SecretFiles every = new SecretFiles((command, input) -> {
            commands.add(command);
            return command.getFirst().getBytes(UTF_8);
        });
        assertThrows(IOException.class, () -> every.readString(file, UTF_8));

        System.setProperty(SecretFiles.EACH_CLOUD_PROPERTY, "true");
        try {
            assertEquals("aws", every.readString(file, UTF_8));
            assertEquals("gcloud", every.readString(config.resolve("secret-gcp.properties"), UTF_8));
            // not a cloud of this env
            assertTrue(every.content(config.resolve("secret-azure.properties")).isEmpty());
        } finally {
            System.clearProperty(SecretFiles.EACH_CLOUD_PROPERTY);
        }
    }

    @Test
    void shouldReadAndWriteFilesUnlessStored() throws IOException {
        Path file = secrets("plain", "");

        files.write(file, "POLARIS_ID=root\n", UTF_8);

        assertEquals("POLARIS_ID=root\n", files.readString(file, UTF_8));
        assertTrue(files.content(config.resolve("secret-gcp.properties")).isEmpty());
        assertTrue(commands.isEmpty());
    }

    @Test
    void shouldReadTheSecretOfTheFileFromTheStoreOnce() throws IOException {
        Path file = secrets("stored", STORED);

        assertEquals("POLARIS_ID=stored\n", files.readString(file, UTF_8));
        files.read(file);

        assertEquals(1, commands.size());
        assertTrue(commands.get(0).contains("afon/stored/secrets/secret.properties"));
    }

    @Test
    void shouldDoWithoutTheSecretsOfACloudButNotTheCommonOnes() throws IOException {
        Path file = secrets("partial", STORED);

        assertTrue(files.content(config.resolve("secret-aws.properties")).isEmpty());
        SecretFiles empty = new SecretFiles((command, input) -> {
            throw new IOException("aws failed: ResourceNotFoundException");
        });
        assertThrows(IOException.class, () -> empty.content(file));
    }

    @Test
    void shouldFailWithoutAccessToTheStore() throws IOException {
        Path file = secrets("denied", STORED);
        SecretFiles denied = new SecretFiles((command, input) -> {
            throw new IOException("aws failed: AccessDeniedException");
        });

        assertThrows(IOException.class, () -> denied.content(config.resolve("secret-aws.properties")));
        assertThrows(IOException.class, () -> denied.content(file));
    }

    @Test
    void shouldStopALoadOfPropertiesOnAFileThatShouldNotBeThere() throws IOException {
        Files.writeString(secrets("leftover", STORED), "POLARIS_ID=root\n");

        assertThrows(UncheckedIOException.class, () -> new FilePropertyProvider(config.toString(), List.of("afon", "secret"), true).getProperties());
    }

    @Test
    void shouldWriteToTheStoreMakingTheSecretIfNeedBe() throws IOException {
        Path file = secrets("written", STORED);
        Path aws = config.resolve("secret-aws.properties");

        files.write(aws, "A=1\n", UTF_8);
        files.write(file, "POLARIS_ID=root\n", UTF_8);

        assertEquals("A=1\n", files.readString(aws, UTF_8));
        assertEquals("POLARIS_ID=root\n", files.readString(file, UTF_8));
        assertTrue(!Files.exists(file) && !Files.exists(aws));
    }

    @Test
    void shouldNotAddAVersionForTheSameContent() throws IOException {
        Path file = secrets("unchanged", STORED);

        files.write(file, "POLARIS_ID=stored\n", UTF_8);

        assertTrue(commands.stream().noneMatch(command -> command.contains("put-secret-value")));
    }

    @Test
    void shouldNameTheSecretForTheCloud() {
        assertEquals("afon/a_b/secrets/secret-aws.properties", SecretFiles.secretName("aws", "a_b", "", "secret-aws.properties"));
        assertEquals("afon-a-b-secrets-secret-azure-properties", SecretFiles.secretName("azure", "a_b", "", "secret-azure.properties"));
        assertEquals("afon/dev/xyz/secrets/secret.properties", SecretFiles.secretName("aws", "dev", "xyz", "secret.properties"));
        assertEquals("afon-dev-xyz-secrets-secret-properties", SecretFiles.secretName("gcp", "dev", "xyz", "secret.properties"));
    }

    @Test
    void shouldNeedTheCloudOfTheRunWhenStored() throws IOException {
        Path file = secrets("no-cloud", STORED);
        System.setProperty(ConfigUtils.AFON_CLOUD_PROPERTY, "ALL");

        assertThrows(IOException.class, () -> files.content(file));
    }
}
