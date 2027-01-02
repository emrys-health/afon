package health.emrys.afon.config;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The secrets of the envs, ie their {@code secret*.properties} files.  In the envs with {@link AfonProperty#SECRETS_STORE_ENABLED} they are not
 * files but secrets of the secret store of the cloud of the run, one per file, named {@link #secretName}, which are read into memory only.
 * Else they are the files of the config dir.  {@code scripts/config/secret-files.sh} does the same for the scripts.
 */
public class SecretFiles {

    /** Runs a command with the input, returning its standard output */
    interface Runner {
        byte[] run(List<String> command, byte[] input) throws IOException;
    }

    private static final String COMMON_FILE = "secret.properties";

    /**
     * System property for a run that is over every cloud, eg the acceptance tests: given no cloud, it reads each {@code secret-<cloud>.properties} from the
     * store of its cloud, and {@code secret.properties}, of which each has a copy, from that of the first cloud that the env is configured for.
     */
    public static final String EACH_CLOUD_PROPERTY = "afon.secrets.each-cloud";

    /** The clouds, each with the property that says an env is configured for it */
    private static final Map<String, AfonProperty> CLOUDS = clouds();

    private static Map<String, AfonProperty> clouds() {
        Map<String, AfonProperty> clouds = new LinkedHashMap<>();
        clouds.put("aws", AfonProperty.AWS_REGION);
        clouds.put("azure", AfonProperty.AZURE_SUBSCRIPTION);
        clouds.put("gcp", AfonProperty.GCP_PROJECT_ID);
        return clouds;
    }

    /** What has been read from the stores in this run, by the command that read it, so that each secret is fetched once */
    private static final Map<String, Optional<byte[]>> FETCHED = new ConcurrentHashMap<>();

    private final Runner                        runner;
    private final Map<String, Optional<byte[]>> fetched;

    public SecretFiles() {
        this(SecretFiles::execute, FETCHED);
    }

    SecretFiles(Runner runner) {
        this(runner, new ConcurrentHashMap<>());
    }

    private SecretFiles(Runner runner, Map<String, Optional<byte[]>> fetched) {
        this.runner = runner;
        this.fetched = fetched;
    }

    /** @return whether the env of the config dir keeps its secrets in the secret store */
    public boolean isStored(Path configDir) {
        return Files.exists(configDir.resolve("afon.properties"))
               && "true".equalsIgnoreCase(properties(configDir).getValue(AfonProperty.SECRETS_STORE_ENABLED, "").trim());
    }

    /**
     * @param project the PROJECT_ID of a project stack, which has the ENV_NAME of the env it is made from but secrets of its own, else blank
     * @return the name of the secret of the file of the env in the secret store of the cloud
     */
    public static String secretName(String cloud, String env, String project, String file) {
        String owner = project.isBlank() ? env : env + "/" + project.trim();
        // Key Vault and Secret Manager allow neither slashes nor dots
        return cloud.equals("aws") ? "afon/" + owner + "/secrets/" + file
                                   : "afon-" + owner.replaceAll("[._/]", "-") + "-secrets-" + file.replace('.', '-');
    }

    /**
     * @param file a secret file of a config dir, which need not exist, as it does not if the env keeps its secrets in the store
     * @return its content, or empty if there is none: the store has no secret of the file, or there is no file
     * @throws IOException as {@link #find}, or if the env keeps its secrets in the store, which does not have {@code secret.properties}
     */
    public Optional<byte[]> content(Path file) throws IOException {
        Optional<byte[]> content = find(file);
        Path path = file.toAbsolutePath();
        // the secrets of all the clouds are in the common file, which every env has
        if (content.isEmpty() && path.getFileName().toString().equals(COMMON_FILE) && isStored(path.getParent())) {
            throw new IOException("The secret store of " + cloud(path.getParent(), COMMON_FILE) + " has no secret of " + COMMON_FILE + " of "
                                  + path.getParent());
        }
        return content;
    }

    /**
     * As {@link #content}, but for a file that may yet to be written, eg of a new env
     *
     * @throws IOException if it cannot be read, or the env keeps its secrets in the store and the file is there too
     */
    public Optional<byte[]> find(Path file) throws IOException {
        Path path = file.toAbsolutePath();
        Path configDir = path.getParent();
        if (isStored(configDir)) {
            if (Files.exists(path) && !Files.readString(path, StandardCharsets.ISO_8859_1).isBlank()) {
                throw new IOException(file + " must not be there, as " + AfonProperty.SECRETS_STORE_ENABLED.getName()
                                      + "=true keeps the secrets in the secret store: 'config-secrets push' moves it there");
            }
            return stored(configDir, path.getFileName().toString());
        }
        return Files.exists(path) ? Optional.of(Files.readAllBytes(path)) : Optional.empty();
    }

    /**
     * @return the content of the secret file, see {@link #content}
     * @throws NoSuchFileException if there is none
     */
    public byte[] read(Path file) throws IOException {
        return content(file).orElseThrow(() -> new NoSuchFileException(file.toString()));
    }

    public String readString(Path file, Charset charset) throws IOException {
        return new String(read(file), charset);
    }

    /**
     * Writes the secret file, which in an env that keeps its secrets in the store is the secret of the file in the store of the cloud of the run,
     * made if need be, and given a new version only if the content is not the one it has.
     */
    public void write(Path file, String content, Charset charset) throws IOException {
        Path path = file.toAbsolutePath();
        Path configDir = path.getParent();
        byte[] bytes = content.getBytes(charset);
        if (!isStored(configDir)) {
            Files.write(path, bytes);
            return;
        }
        String name = path.getFileName().toString();
        if (stored(configDir, name).map(existing -> trimmed(existing).equals(trimmed(bytes))).orElse(false)) {
            return;
        }
        Secret secret = secret(configDir, name);
        try {
            runner.run(secret.update(), bytes);
        } catch (IOException e) {
            if (!isNotFound(e.getMessage())) {
                throw e;
            }
            runner.run(secret.create(), bytes);
        }
        fetched.clear();
    }

    private static String trimmed(byte[] content) {
        return new String(content, StandardCharsets.UTF_8).stripTrailing();
    }

    /** The commands on the secret of a file; those that write it are given its content as their input */
    private record Secret(String cloud, String name, List<String> get, List<String> update, List<String> create) {
    }

    private Secret secret(Path configDir, String file) throws IOException {
        String cloud = cloud(configDir, file);
        AfonPropertyProvider properties = properties(configDir);
        String name = secretName(cloud, required(properties, AfonProperty.ENV_NAME, configDir),
                                 properties.getValue(AfonProperty.PROJECT_ID, ""), file);
        return switch (cloud) {
            case "aws" -> {
                String region = properties.getValue(AfonProperty.AWS_REGION, "").trim();
                List<String> regionArgs = region.isEmpty() ? List.of() : List.of("--region", region);
                yield new Secret(cloud, name,
                                 command(regionArgs, "aws", "secretsmanager", "get-secret-value", "--secret-id", name,
                                         "--query", "SecretString", "--output", "text"),
                                 command(regionArgs, "aws", "secretsmanager", "put-secret-value", "--secret-id", name,
                                         "--secret-string", "file:///dev/stdin"),
                                 command(regionArgs, "aws", "secretsmanager", "create-secret", "--name", name,
                                         "--secret-string", "file:///dev/stdin"));
            }
            case "azure" -> {
                String vault = required(properties, AfonProperty.AZURE_KEY_VAULT_NAME, configDir);
                // read as JSON, which keeps the lines of the value as they are; set makes the secret or a new version of it
                List<String> set = List.of("az", "keyvault", "secret", "set", "--vault-name", vault, "--name", name,
                                           "--file", "/dev/stdin", "--output", "none");
                yield new Secret(cloud, name, List.of("az", "keyvault", "secret", "show", "--vault-name", vault, "--name", name,
                                                      "--query", "value", "-o", "json"), set, set);
            }
            default -> {
                String project = "--project=" + required(properties, AfonProperty.GCP_PROJECT_ID, configDir);
                yield new Secret(cloud, name,
                                 List.of("gcloud", "secrets", "versions", "access", "latest", "--secret=" + name, project),
                                 List.of("gcloud", "secrets", "versions", "add", name, "--data-file=-", project),
                                 List.of("gcloud", "secrets", "create", name, "--data-file=-", "--replication-policy=automatic", project));
            }
        };
    }

    private static List<String> command(List<String> options, String... command) {
        List<String> all = new ArrayList<>(Arrays.asList(command));
        all.addAll(options);
        return all;
    }

    /** @return the content of the secret of the file in the store of the cloud of the run, or empty if the store does not have it */
    private Optional<byte[]> stored(Path configDir, String file) throws IOException {
        // over every cloud, the file of one that the env is not configured for has no store
        if (overEveryCloud() && cloudOfFile(file).map(cloud -> !isConfigured(configDir, cloud)).orElse(false)) {
            return Optional.empty();
        }
        Secret secret = secret(configDir, file);
        String key = String.join(" ", secret.get());
        Optional<byte[]> content = fetched.get(key);
        if (content == null) {
            try {
                byte[] output = runner.run(secret.get(), new byte[0]);
                content = Optional.of(secret.cloud().equals("azure")
                                      ? new ObjectMapper().readValue(output, String.class).getBytes(StandardCharsets.UTF_8)
                                      : output);
            } catch (IOException e) {
                if (!isNotFound(e.getMessage())) {
                    throw e;
                }
                content = Optional.empty();
            }
            fetched.put(key, content);
        }
        return content;
    }

    /** Whether the command failed for want of the secret, rather than, say, of the access to it */
    private static boolean isNotFound(String error) {
        return error != null && (error.contains("ResourceNotFoundException") || error.contains("SecretNotFound") || error.contains("NOT_FOUND"));
    }

    private static String required(AfonPropertyProvider properties, AfonProperty property, Path configDir) throws IOException {
        String value = properties.getValue(property, "").trim();
        if (value.isEmpty()) {
            throw new IOException(property.getName() + " must be set in " + configDir + " to read the secrets from the store");
        }
        return value;
    }

    private static AfonPropertyProvider properties(Path configDir) {
        // the afon files only, which are never in the store
        return new FilePropertyProvider(configDir.toString(), List.of("afon"), true);
    }

    private static String runCloud() {
        return ConfigUtils.afonCloud().trim().toLowerCase();
    }

    /** @return whether the run reads the file of each cloud from its store, see {@link #EACH_CLOUD_PROPERTY} */
    private static boolean overEveryCloud() {
        return Boolean.getBoolean(EACH_CLOUD_PROPERTY) && !CLOUDS.containsKey(runCloud());
    }

    private static Optional<String> cloudOfFile(String file) {
        return CLOUDS.keySet().stream().filter(cloud -> file.equals("secret-" + cloud + ".properties")).findFirst();
    }

    private static boolean isConfigured(Path configDir, String cloud) {
        return !properties(configDir).getValue(CLOUDS.get(cloud), "").isBlank();
    }

    /** @return the cloud whose secret store has the file: that of the run, unless it is over every cloud */
    private static String cloud(Path configDir, String file) throws IOException {
        String cloud = runCloud();
        if (overEveryCloud()) {
            cloud = cloudOfFile(file).or(() -> CLOUDS.keySet().stream().filter(each -> isConfigured(configDir, each)).findFirst()).orElse(cloud);
        }
        if (!CLOUDS.containsKey(cloud)) {
            throw new IOException("Give the cloud of the run, eg with '-c aws': " + AfonProperty.SECRETS_STORE_ENABLED.getName()
                                  + "=true in " + configDir.resolve("afon.properties") + " needs it to tell which secret store to read");
        }
        return cloud;
    }

    private static byte[] execute(List<String> command, byte[] input) throws IOException {
        Path errors = Files.createTempFile("afon-command", ".err");
        try {
            Process process = new ProcessBuilder(command).redirectError(errors.toFile()).start();
            Thread writer = new Thread(() -> {
                try (var stdin = process.getOutputStream()) {
                    stdin.write(input);
                } catch (IOException e) {
                    // the exit value says that the command failed
                }
            });
            writer.start();
            byte[] output = process.getInputStream().readAllBytes();
            int status = process.waitFor();
            writer.join();
            if (status != 0) {
                throw new IOException(command.get(0) + " failed: " + Files.readString(errors).strip());
            }
            return output;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted running " + command.get(0), e);
        } finally {
            Files.deleteIfExists(errors);
        }
    }
}
