package health.emrys.afon.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TofuEncryptionTest {

    private static final String ENCRYPTED = "{\"encrypted_data\": \"abc\"}";

    @TempDir
    Path home;

    private final List<List<String>> commands = new ArrayList<>();

    private final List<String> warnings = new ArrayList<>();

    private final TofuEncryption encryption = new TofuEncryption((command, dir, env) -> {
        commands.add(command);
        return command.get(0).equals("tofu") ? "{\"resources\": []}" : "dummy-key-for-the-tests\n";
    }, warnings::add);

    private Path state(String env, String properties) throws IOException {
        Path config = Files.createDirectories(home.resolve("config-" + env));
        Files.writeString(config.resolve("afon.properties"), "ENV_NAME=" + env + "\n" + properties);
        return Files.createDirectories(home.resolve("cdktf-" + env)).resolve("terraform.aws-tre.tfstate");
    }

    @Test
    void shouldGiveNoSettingsUnlessEnabled() throws IOException {
        assertTrue(encryption.settings(state("off", "")).isEmpty());
        assertTrue(commands.isEmpty());
        assertTrue(warnings.isEmpty());
    }

    @Test
    void shouldWarnOnceOfSecretsInPlainTextInTheState() throws IOException {
        Path state = state("stored", "SECRETS_STORE_ENABLED=true\n");

        assertTrue(encryption.settings(state).isEmpty());
        assertTrue(encryption.settings(state).isEmpty());

        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("TOFU_ENCRYPTION_ENABLED=true"));
    }

    @Test
    void shouldEnforceEncryptionOfANewState() throws IOException {
        String settings = encryption.settings(state("new", "TOFU_ENCRYPTION_ENABLED=true\n")).orElseThrow();

        assertTrue(settings.contains("enforced = true"));
        assertFalse(settings.contains("unencrypted"));
        assertTrue(commands.get(0).contains("afon-key/new"));
    }

    @Test
    void shouldLetAPlainStateBeMigrated() throws IOException {
        Path state = state("migrate", "TOFU_ENCRYPTION_ENABLED=true\n");
        Files.writeString(state, "{\"resources\": []}");

        String settings = encryption.settings(state).orElseThrow();

        assertTrue(settings.contains("method.unencrypted.migrate"));
        assertFalse(settings.contains("enforced"));
    }

    @Test
    void shouldReadAnEncryptedStateThroughTofu() throws IOException {
        Path state = state("read", "TOFU_ENCRYPTION_ENABLED=true\n");
        Files.writeString(state, ENCRYPTED);

        assertEquals("{\"resources\": []}", encryption.read(state));
    }

    @Test
    void shouldFailOnAnEncryptedStateWhenNotEnabled() throws IOException {
        Path state = state("disabled", "");
        Files.writeString(state, ENCRYPTED);

        assertThrows(IOException.class, () -> encryption.read(state));
        assertThrows(IOException.class, () -> encryption.settings(state));
    }
}
