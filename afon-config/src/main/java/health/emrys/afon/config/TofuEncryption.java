package health.emrys.afon.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * The encryption of the tofu state and plans of the envs with {@link AfonProperty#TOFU_ENCRYPTION_ENABLED}: the settings that tofu is
 * given in {@code TF_ENCRYPTION}, whose passphrase is the key of the env in the secret store of the cloud of the stack, and the reading of a
 * state, which tofu decrypts.  {@code scripts/tofu/encryption.sh} does the same for the scripts.
 * <p>
 * The key is fetched with the cloud CLI, and it and the decrypted state are never written to disk.
 */
public class TofuEncryption {

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9+/=_-]{16,}");

    private static final Map<List<String>, String> KEYS = new ConcurrentHashMap<>();

    /** Runs a command, returning its standard output */
    interface Runner {
        String run(List<String> command, Path dir, Map<String, String> env) throws IOException;
    }

    private static final Logger logger = LoggerFactory.getLogger(TofuEncryption.class);

    /** The config dirs that have been warned of, so that a run says it once */
    private static final Set<Path> WARNED = ConcurrentHashMap.newKeySet();

    private final Runner           runner;
    private final Consumer<String> warnings;

    public TofuEncryption() {
        this(TofuEncryption::execute, logger::warn);
    }

    TofuEncryption(Runner runner, Consumer<String> warnings) {
        this.runner = runner;
        this.warnings = warnings;
    }

    /** @return the state file of the stack dir {@code <cdktf>/stacks/<stack-id>} */
    public static Path stateOf(Path stackDir) {
        Path dir = stackDir.toAbsolutePath().normalize();
        return dir.getParent().resolveSibling("terraform." + dir.getFileName() + ".tfstate");
    }

    /**
     * A state that is not encrypted yet is migrated: tofu may read it as it is, and writes it encrypted.  Otherwise it is enforced.
     *
     * @return the value of {@code TF_ENCRYPTION} for the tofu runs on the state, or empty if its env does not encrypt
     * @throws IOException if the env encrypts and its key cannot be fetched, or it does not encrypt but the state is encrypted
     */
    public Optional<String> settings(Path tfState) throws IOException {
        boolean encrypted = Files.exists(tfState) && isEncrypted(Files.readString(tfState));
        Path configDir = configDir(tfState);
        if (!Files.exists(configDir.resolve("afon.properties"))) {
            if (encrypted) {
                throw new IOException("The tofu state " + tfState + " is encrypted, but there is no config in " + configDir);
            }
            return Optional.empty();
        }
        AfonPropertyProvider properties = new FilePropertyProvider(configDir.toString(), List.of("afon"), true);
        if (!"true".equalsIgnoreCase(value(properties, AfonProperty.TOFU_ENCRYPTION_ENABLED))) {
            if (!encrypted && "true".equalsIgnoreCase(value(properties, AfonProperty.SECRETS_STORE_ENABLED)) && WARNED.add(configDir)) {
                warnings.accept("The secrets of " + configDir + " are in the secret store, but its tofu state and plans hold them in plain text: set "
                                + AfonProperty.TOFU_ENCRYPTION_ENABLED.getName() + "=true in " + configDir.resolve("afon.properties"));
            }
            if (encrypted) {
                throw new IOException("The tofu state " + tfState + " is encrypted: set " + AfonProperty.TOFU_ENCRYPTION_ENABLED.getName()
                                      + "=true in " + configDir.resolve("afon.properties") + ", or run 'tofu-key decrypt'");
            }
            return Optional.empty();
        }
        boolean migrating = Files.exists(tfState) && !encrypted && !Files.readString(tfState).isBlank();
        return Optional.of(settings(key(properties, cloudOf(tfState)), migrating));
    }

    /**
     * @return the content of the state, decrypted if it is encrypted
     * @throws IOException if it cannot be read or decrypted
     */
    public String read(Path tfState) throws IOException {
        String content = Files.readString(tfState);
        if (!isEncrypted(content)) {
            return content;
        }
        String settings = settings(tfState).orElseThrow(() -> new IOException("No key to decrypt the tofu state " + tfState));
        // a dir with nothing but a copy of the state, which tofu reads as that of the local backend, with no init
        Path dir = Files.createTempDirectory("afon-tfstate");
        Path copy = dir.resolve("terraform.tfstate");
        try {
            Files.copy(tfState, copy, StandardCopyOption.REPLACE_EXISTING);
            return runner.run(List.of("tofu", "state", "pull"), dir, Map.of("TF_ENCRYPTION", settings));
        } finally {
            Files.deleteIfExists(copy);
            Files.deleteIfExists(dir);
        }
    }

    private static boolean isEncrypted(String content) {
        try {
            return !content.isBlank() && new ObjectMapper().readTree(content).has("encrypted_data");
        } catch (IOException e) {
            // not a state at all, which is for the reader of it to report
            return false;
        }
    }

    /** @return the config dir of the env of the state, ie {@code config-<env>} next to its {@code cdktf-<env>}, else that of the run */
    static Path configDir(Path tfState) throws IOException {
        Path cdktf = tfState.toAbsolutePath().getParent();
        if (Files.exists(cdktf)) {
            cdktf = cdktf.toRealPath();
        }
        String name = String.valueOf(cdktf.getFileName());
        if (name.startsWith("cdktf-")) {
            Path config = cdktf.resolveSibling("config-" + name.substring("cdktf-".length()));
            if (Files.isDirectory(config)) {
                return config;
            }
        }
        return Path.of(ConfigUtils.configDir());
    }

    /** @return the cloud of the state {@code terraform.<cloud>[-<name>].tfstate} */
    static String cloudOf(Path tfState) throws IOException {
        String name = tfState.getFileName().toString();
        return List.of("aws", "azure", "gcp").stream()
                   .filter(cloud -> name.startsWith("terraform." + cloud + "-") || name.equals("terraform." + cloud + ".tfstate"))
                   .findFirst()
                   .orElseThrow(() -> new IOException("Cannot tell the cloud of the tofu state " + tfState));
    }

    private static String value(AfonPropertyProvider properties, AfonProperty property) {
        return properties.getValue(property, "").trim();
    }

    private static String required(AfonPropertyProvider properties, AfonProperty property) throws IOException {
        String value = value(properties, property);
        if (value.isEmpty()) {
            throw new IOException(property.getName() + " must be set to fetch the encryption key");
        }
        return value;
    }

    String key(AfonPropertyProvider properties, String cloud) throws IOException {
        String env = required(properties, AfonProperty.ENV_NAME);
        List<String> command = new ArrayList<>();
        switch (cloud) {
            case "aws" -> {
                command.addAll(List.of("aws", "secretsmanager", "get-secret-value", "--secret-id", "afon-key/" + env,
                                       "--query", "SecretString", "--output", "text"));
                String region = value(properties, AfonProperty.AWS_REGION);
                if (!region.isEmpty()) {
                    command.addAll(List.of("--region", region));
                }
            }
            case "azure" -> command.addAll(List.of("az", "keyvault", "secret", "show",
                                                   "--vault-name", required(properties, AfonProperty.AZURE_KEY_VAULT_NAME),
                                                   "--name", "afon-key-" + env.replaceAll("[._]", "-"),
                                                   "--query", "value", "-o", "tsv"));
            default -> command.addAll(List.of("gcloud", "secrets", "versions", "access", "latest",
                                              "--secret=afon-key-" + env.replaceAll("[._]", "-"),
                                              "--project=" + required(properties, AfonProperty.GCP_PROJECT_ID)));
        }
        String key = KEYS.get(command);
        if (key == null) {
            key = runner.run(command, null, Map.of()).trim();
            // it goes into a quoted string of the settings, and pbkdf2 needs 16 characters
            if (!KEY.matcher(key).matches()) {
                throw new IOException("The encryption key of env " + env + " on " + cloud + " is not a key of at least 16 characters");
            }
            KEYS.put(List.copyOf(command), key);
        }
        return key;
    }

    private static String settings(String key, boolean migrating) {
        String method = migrating
            ? """
                method = method.aes_gcm.env
                  fallback {
                    method = method.unencrypted.migrate
                  }"""
            : """
                method = method.aes_gcm.env
                  enforced = true""";
        return """
            key_provider "pbkdf2" "env" {
              passphrase = "%s"
            }
            method "aes_gcm" "env" {
              keys = key_provider.pbkdf2.env
            }
            %sstate {
              %s
            }
            plan {
              %s
            }
            """.formatted(key, migrating ? "method \"unencrypted\" \"migrate\" {}\n" : "", method, method);
    }

    static String execute(List<String> command, Path dir, Map<String, String> env) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command);
        if (dir != null) {
            builder.directory(dir.toFile());
        }
        builder.environment().putAll(env);
        Path errors = Files.createTempFile("afon-command", ".err");
        try {
            Process process = builder.redirectError(errors.toFile()).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (process.waitFor() != 0) {
                throw new IOException(String.join(" ", command) + " failed: " + Files.readString(errors).strip());
            }
            return output;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UncheckedIOException(new IOException("Interrupted running " + String.join(" ", command), e));
        } finally {
            Files.deleteIfExists(errors);
        }
    }
}
