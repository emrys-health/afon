package health.emrys.afon.project;

import java.io.StringReader;
import health.emrys.afon.config.SecretFiles;
import health.emrys.afon.config.AfonCatalogs;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.ConfigUtils;
import health.emrys.afon.config.FilePropertyProvider;
import org.jspecify.annotations.NonNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static health.emrys.afon.config.AfonProperty.*;

/**
 * The env of a project stack: its config, {@code config-<project-stack>}, and its cdktf, {@code cdktf-<project-stack>}, both in the Afon home, as an env
 * is for any deployment.  They keep the stacks, tofu state and kubeconfigs of the project stack apart from those of every other env and
 * project stack, and stay as the record of its deployments, see {@link ProjectStackHome} for running in it.
 * <p>
 * The config is made from the config of the deployer's env that the project stack names, which holds what {@code project.yaml} does not (the account, node pools,
 * secrets), with the properties derived from {@code project.yaml} written over it: the scripts source the properties files, and the
 * Java side reads them, so both see one config, the later line of a file winning.  Configuring again replaces the files, so the config
 * of a project stack is always what its {@code project.yaml} and its env say.
 */
public final class ProjectStackEnv {

    public static final String CONFIG_PREFIX = "config-";
    public static final String CDKTF_PREFIX = "cdktf-";

    static final String COMMON_FILE = "afon.properties";
    static final String BLOCK_HEADER = "# --- Derived from project.yaml by manage-project-stack: do not edit, configure it again ---";

    /**
     * What a properties file may be given, as it is sourced by a shell: no space, quote, {@code $}, {@code ;} or the like, but the {@code ,} of a node pool and the {@code ?} and {@code =} of the parameters of a database URL.
     */
    private static final Pattern SAFE_VALUE = Pattern.compile("[A-Za-z0-9._:/@,\\[\\]+?=-]+");

    private static final SecureRandom RANDOM = new SecureRandom();

    private ProjectStackEnv() {
    }

    /**
     * @return the config dir of the deployer's env, {@code <afon-home>/config-<env>}, which a project stack is made from.  In the home of a project stack, which
     * links no env, it is that of the Afon home that the project stack's home is made from, found through its {@code projects} link, as a project stack that
     * names another's, eg a TRE that names a Data Provider, is looked up in the config of that one's env
     * @throws IllegalArgumentException if {@code env} is not the name of an env, ie it could name a path
     */
    public static @NonNull Path envConfigDir(Path afonHome, String env) {
        if (!env.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
            throw new IllegalArgumentException(String.format("'%s' is not the name of an env, eg dev for config-dev", env));
        }
        Path dir = afonHome.resolve(CONFIG_PREFIX + env);
        if (!Files.isDirectory(dir)) {
            Path shared = sharedAfonHome(afonHome);
            if (shared != null && Files.isDirectory(shared.resolve(CONFIG_PREFIX + env))) {
                return shared.resolve(CONFIG_PREFIX + env);
            }
        }
        return dir;
    }

    /**
     * The config to read for what a project stack is made from: that of its env or, where there is none, as in an Afon home that the project stack was
     * pulled into by {@code project-store}, the project stack's own config, {@code config-<project-stack>}.  That one has the names that
     * {@code configure} derived, so what reads it must take them as they are, and not derive them from it again.
     *
     * @param envConfig the config dir of the env the project stack is made from
     * @return {@code envConfig} if it is a dir or the project stack is not configured, else the project stack's own config dir
     */
    public static @NonNull Path configMadeFrom(Path afonHome, ProjectStack projectStack, Path envConfig) {
        if (Files.isDirectory(envConfig)) {
            return envConfig;
        }
        Path own = envConfigDir(afonHome, projectStack.id().value());
        return Files.isDirectory(own) ? own : envConfig;
    }

    /**
     * @return the Afon home that the home of a project stack is made from, which is where its {@code projects} entry is linked from, or {@code null} if
     * the home is not a project stack's, ie its {@code projects} entry is not a link
     */
    private static Path sharedAfonHome(Path afonHome) {
        Path projectStacks = afonHome.resolve(FileProjectStackProvider.PROJECTS_DIR);
        try {
            return Files.isSymbolicLink(projectStacks) ? projectStacks.toRealPath().getParent() : null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * The stacks of a project stack read the copy of its file that {@code configure} makes in its config, not the file: a file changed since, eg a member added to
     * it, is not what they deploy.
     *
     * @return whether the project stack's file was changed after {@code configure} made the copy of it; not if there is no copy, which is another matter, that
     * the project stack is not configured
     */
    public static boolean fileIsNewerThanItsCopy(Path afonHome, ProjectStack projectStack, Path projectFile) {
        Path copy = configDir(afonHome, projectStack).resolve(FileProjectStackProvider.FILE);
        try {
            return Files.isRegularFile(copy) && Files.isRegularFile(projectFile)
                   && Files.getLastModifiedTime(projectFile).compareTo(Files.getLastModifiedTime(copy)) > 0;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * @return the config dir of the project stack, {@code <afon-home>/config-<project-stack>}
     */
    public static @NonNull Path configDir(Path afonHome, ProjectStack projectStack) {
        return afonHome.resolve(CONFIG_PREFIX + projectStack.id());
    }

    /**
     * @return the cdktf dir of the project stack, {@code <afon-home>/cdktf-<project-stack>}
     */
    public static @NonNull Path cdktfDir(Path afonHome, ProjectStack projectStack) {
        return afonHome.resolve(CDKTF_PREFIX + projectStack.id());
    }

    /**
     * @return the properties derived from the project stack, by the name of the properties file they go in, {@code afon.properties} for those
     * of every cloud and {@code afon-<cloud>.properties} for those of the project stack's cloud
     * @throws ProjectStackException if a value cannot be written to a properties file that a shell sources
     */
    public static Map<String, Map<String, String>> derive(ProjectStack projectStack) {
        return derive(projectStack, null);
    }

    /**
     * As {@link #derive(ProjectStack)}, with the kubeconfig of the identity project stack's cluster, which a TRE project stack's stacks configure its
     * Keycloak through, or {@code null} if it names none.
     */
    public static Map<String, Map<String, String>> derive(ProjectStack projectStack, Path identityKubeconfig) {
        return derive(projectStack, identityKubeconfig, null);
    }

    /**
     * As {@link #derive(ProjectStack, Path)}, with the names of the project stack's resources, which depend on the config the project stack is made from, if
     * it is given, see {@link ProjectStackNames}.
     *
     * @param env the config the project stack is made from, with its references resolved, or {@code null} for no names
     */
    public static Map<String, Map<String, String>> derive(ProjectStack projectStack, Path identityKubeconfig, Properties env) {
        return derive(projectStack, identityKubeconfig, null, env);
    }

    /**
     * As {@link #derive(ProjectStack, Path, Properties)}, with the cloud of the identity project stack's cluster, which differs from the project stack's when the
     * identity is on another cloud, eg a Data Provider on Azure that uses an identity on AWS: the kubectl context of the port-forward to Keycloak is then
     * checked to be of that cloud.
     *
     * @param identityCloud the cloud of the identity project stack, or {@code null} if it names none
     */
    public static Map<String, Map<String, String>> derive(ProjectStack projectStack, Path identityKubeconfig, AfonCloud identityCloud, Properties env) {
        AfonCloud cloud = projectStack.cloud();
        String prefix = cloud.name() + "_";
        Map<String, String> common = new LinkedHashMap<>();
        Map<String, String> cloudSpecific = new LinkedHashMap<>();
        common.put(PROJECT_ID.getName(), projectStack.id().value());
        if (identityKubeconfig != null) {
            common.put(KEYCLOAK_KUBECONFIG.getName(), identityKubeconfig.toString());
            if (identityCloud != null && identityCloud != cloud) {
                common.put(KEYCLOAK_CLOUD.getName(), identityCloud.toString().toLowerCase(java.util.Locale.ROOT));
            }
        }
        if (projectStack.egressIp() != null) {
            cloudSpecific.put(prefix + "EGRESS_IP", projectStack.egressIp());
        }
        if (!projectStack.nodePool().isEmpty()) {
            String property = switch (cloud) {
                case AZURE -> AZURE_AKS_NODE_POOL.getName();
                case GCP -> GCP_GKE_NODE_POOL.getName();
                case AWS -> AWS_EKS_NODE_POOL.getName();
            };
            cloudSpecific.put(property, projectStack.nodePool().entrySet().stream().map(e -> e.getKey() + ":" + e.getValue())
                                              .collect(Collectors.joining(",")));
        }
        if (projectStack instanceof IdentityProjectStack identity) {
            // it deploys the identity, so it uses no other: nothing of the clients, the Data Providers or the TRE, and no external identity
            if (identity.domain() != null) {
                cloudSpecific.put(prefix + "OIDC_DOMAIN_NAME", identity.domain());
            }
        } else if (projectStack instanceof DataProjectStack data) {
            // a Data Provider deploys its Polaris, with nothing of the clients, the Data Providers or the TRE, and it trusts the central identity, which
            // is at the host of its issuer: that is its OIDC domain, as the config reads the issuer as being at the OIDC domain of the cloud
            if (data.domain() != null) {
                cloudSpecific.put(prefix + "POLARIS_DOMAIN_NAME", data.domain());
            }
            DataProjectStack.Identity identity = data.identity();
            common.put(OIDC_ISSUER_URL.getName(), identity.issuerUrl());
            common.put(OIDC_ACR.getName(), identity.acr());
            common.put(OIDC_AUDIENCE.getName(), identity.audience());
            String issuerHost = issuerHost(identity.issuerUrl());
            if (issuerHost != null) {
                cloudSpecific.put(prefix + "OIDC_DOMAIN_NAME", issuerHost);
            }
        } else {
            deriveTre((TreProjectStack) projectStack, prefix, common, cloudSpecific);
        }

        Map<String, Map<String, String>> byFile = new LinkedHashMap<>();
        byFile.put(COMMON_FILE, common);
        byFile.put("afon-" + cloud.toString().toLowerCase(Locale.ROOT) + ".properties", cloudSpecific);
        if (projectStack instanceof TreProjectStack tre) {
            byFile.putAll(deriveDataProviders(tre, env));
        }
        if (projectStack instanceof DataProjectStack) {
            // a Data Provider holds its own catalogs and no others: the stack makes those of every cloud that the config lists, so those of the other
            // clouds, which the env lists for its own stacks, are emptied (the project stack's cloud has its own list, from the names of its resources)
            for (AfonCloud other : AfonCloud.values()) {
                if (other != cloud) {
                    byFile.computeIfAbsent("catalogs-" + other.toString().toLowerCase(Locale.ROOT) + ".properties", file -> new LinkedHashMap<>())
                          .put(other.toString().toUpperCase(Locale.ROOT) + "_CATALOG_IDS", "");
                }
            }
        }
        if (env != null) {
            // the names of the project stack's resources go first, so that what the file says is not overridden by them
            ProjectStackNames.derive(projectStack, env, projectStack.env()).forEach((file, names) -> {
                Map<String, String> explicit = byFile.getOrDefault(file, Map.of());
                Map<String, String> merged = new LinkedHashMap<>(names);
                merged.putAll(explicit);
                byFile.put(file, merged);
            });
        }
        List<String> problems = new ArrayList<>();
        byFile.values().forEach(properties -> properties.forEach((name, value) -> {
            if (!value.isEmpty() && !SAFE_VALUE.matcher(value).matches()) {
                problems.add(String.format("%s '%s' has a character that a properties file sourced by a shell cannot hold", name, value));
            }
        }));
        if (!problems.isEmpty()) {
            throw new ProjectStackException(FileProjectStackProvider.FILE, problems);
        }
        return byFile;
    }

    /** @return the host of an issuer URL, or {@code null} if it has none */
    private static String issuerHost(String issuerUrl) {
        try {
            String host = java.net.URI.create(issuerUrl).getHost();
            return host == null || host.isBlank() ? null : host;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void deriveTre(TreProjectStack projectStack, String prefix, Map<String, String> common, Map<String, String> cloudSpecific) {
        TreProjectStack.Identity identity = projectStack.identity();
        common.put(OIDC_ISSUER_URL.getName(), identity.issuerUrl());
        common.put(OIDC_AUDIENCE.getName(), identity.treClient());
        // the TRE signs its members in with the project stack's client, not the env's: its tokens carry the project stack's audience, claim and acr.  The id and the
        // secret of the client are written together, see configure
        common.put(OIDC_GIT_AUDIENCE.getName(), identity.gitClient());
        common.put(OIDC_ACR.getName(), identity.acr());
        common.put(OIDC_PROJECT_CLAIM.getName(), identity.projectClaim());
        projectStack.smokeMember().ifPresent(member -> common.put(SMOKE_MEMBER.getName(), member.email()));
        common.put(OIDC_USER_CLAIM.getName(), identity.userClaim());
        if (projectStack.tre().teardown() != null) {
            common.put(TRE_TEARDOWN_TIME.getName(), projectStack.tre().teardown());
        }
        common.put(TRE_TEARDOWN_TIME_ZONE.getName(), projectStack.tre().timeZone());

        cloudSpecific.put(prefix + "KEYCLOAK_EXTERNAL", "true");
        // the TRE's OIDC domain is the identity's, which the issuer names: the config reads the issuer as being at the OIDC domain of the cloud, and the
        // identity is not at the env's own, when it is deployed by a project stack, so it would otherwise be refused
        String issuerHost = issuerHost(identity.issuerUrl());
        if (issuerHost != null) {
            cloudSpecific.put(prefix + "OIDC_DOMAIN_NAME", issuerHost);
        }
        cloudSpecific.put(prefix + "AUDIT_BUCKET", projectStack.create().auditBucket());
        if (projectStack.create().gitBucket() != null) {
            cloudSpecific.put(prefix + "GITEA_BUCKET", projectStack.create().gitBucket());
        }
        projectStack.tre().domains().forEach((property, domain) -> (property.startsWith(prefix) ? cloudSpecific : common).put(property, domain));
    }

    /**
     * The catalogs of the Data Providers that the project stack names, as catalogs like any other, in the {@code catalogs-<cloud>.properties} of the cloud of each
     * one's storage, with the source {@link AfonCatalogs.Source#DATA_PROVIDER}: {@code <CLOUD>_CATALOG_IDS}, which keeps the ids that the config the project stack is
     * made from lists, and for each id {@code _CATALOG_NAME_<id>} (its name at the endpoint), {@code _CATALOG_TYPE_<id>} ({@code rest}, as it is an Iceberg REST
     * catalog that is reached), {@code _CATALOG_SOURCE_<id>}, {@code _CATALOG_URI_<id>}, {@code _CATALOG_AUDIENCE_<id>} and {@code _BUCKET_NAME_<id>} (its
     * storage, which is the Data Provider's).  The id is that of the entry, with its hyphens as underscores, for it names properties that a shell sources.
     * The scripts that make and delete the storage of a stack's catalogs skip those of this source.
     *
     * @param env the config the project stack is made from, or {@code null} for none
     */
    private static Map<String, Map<String, String>> deriveDataProviders(TreProjectStack projectStack, Properties env) {
        Map<String, Map<String, String>> byFile = new LinkedHashMap<>();
        Map<String, Set<String>> ids = new LinkedHashMap<>();
        for (TreProjectStack.DataProvider provider : projectStack.dataProviders()) {
            String prefix = provider.cloud().name() + "_";
            String file = "catalogs-" + provider.cloud().toString().toLowerCase(Locale.ROOT) + ".properties";
            Map<String, String> catalogs = byFile.computeIfAbsent(file, f -> new LinkedHashMap<>());
            Set<String> ofCloud = ids.computeIfAbsent(file, f -> {
                Set<String> existing = new LinkedHashSet<>();
                if (env != null) {
                    for (String id : env.getProperty(prefix + "CATALOG_IDS", "").split(",")) {
                        if (!id.isBlank()) {
                            existing.add(id.trim());
                        }
                    }
                }
                return existing;
            });
            String id = provider.id().replace('-', '_');
            if (!ofCloud.add(id)) {
                throw new ProjectStackException(FileProjectStackProvider.FILE, List.of(String.format(
                    "dataProviders: '%s' is the catalog id '%s', which another catalog of %s has already", provider.id(), id, provider.cloud())));
            }
            catalogs.put(prefix + "CATALOG_NAME_" + id, provider.catalogName());
            catalogs.put(prefix + "CATALOG_TYPE_" + id, "rest");
            catalogs.put(prefix + "CATALOG_SOURCE_" + id, AfonCatalogs.Source.DATA_PROVIDER.value());
            catalogs.put(prefix + "CATALOG_URI_" + id, provider.catalogUri());
            catalogs.put(prefix + "CATALOG_AUDIENCE_" + id, provider.audience());
            catalogs.put(prefix + "BUCKET_NAME_" + id, provider.bucket());
        }
        ids.forEach((file, ofCloud) -> {
            Map<String, String> catalogs = new LinkedHashMap<>();
            catalogs.put(file.substring("catalogs-".length(), file.length() - ".properties".length()).toUpperCase(Locale.ROOT) + "_CATALOG_IDS",
                         String.join(",", ofCloud));
            catalogs.putAll(byFile.get(file));
            byFile.put(file, catalogs);
        });
        return byFile;
    }

    /**
     * Configures the project stack: makes its config env, replacing what an earlier configure made: the files of the config dir of the env it is made from, with the derived
     * properties written at the end of the properties files, and {@code project.yaml} itself, as the record of what was deployed.
     * The cdktf dir is made, empty, if it is absent.
     *
     * @param envConfig   the config dir of the env the project stack is made from, {@code config-<env>}, which holds what the project stack file does not
     * @param projectFile the project stack file, which is copied into the config env
     * @return the config dir of the project stack
     * @throws IllegalArgumentException if the config dir is not a dir, or is that of the project stack itself
     * @throws UncheckedIOException     if a file cannot be read or written
     */
    public static Path configure(ProjectStack projectStack, Path envConfig, Path afonHome, Path projectFile) {
        if (!Files.isDirectory(envConfig)) {
            throw new IllegalArgumentException("The config dir " + envConfig + " is not a directory");
        }
        Path target = configDir(afonHome, projectStack);
        if (envConfig.toAbsolutePath().normalize().equals(target.toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("The config dir " + envConfig + " is that of the project stack itself: name another env for it to be made from");
        }
        // the config the project stack is made from, with its references resolved, which the names of the project stack's resources depend on (the account)
        Properties envProperties = envProperties(envConfig);
        IdentityRef identityRef = identityRef(projectStack, afonHome);
        Map<String, Map<String, String>> derived = derive(projectStack, identityRef == null ? null : identityRef.kubeconfig(),
                                                          identityRef == null ? null : identityRef.cloud(), envProperties);
        if (projectStack instanceof DataProjectStack data) {
            admitTheTres(data, afonHome, envProperties, derived);
        }
        if (projectStack instanceof TreProjectStack tre) {
            // both in secret.properties, where the env has them and which is read after afon.properties, so that the env's client id does not override the project stack's
            Map<String, String> secrets = derived.computeIfAbsent("secret.properties", file -> new LinkedHashMap<>());
            secrets.put(OAUTH2_CLIENT_ID.getName(), tre.identity().treClient());
            secrets.put(OAUTH2_CLIENT_SECRET.getName(), clientSecretOf(tre, afonHome));
            secrets.put(OIDC_GIT_CLIENT_SECRET.getName(), secretOf(tre, afonHome, "git", "the Git client " + tre.identity().gitClient()));
            // each project's TRE gets its own Pomerium secrets, reusing any already in the project's secret.properties so a rerun does not sign everyone out
            Properties existingSecrets = readProperties(target.resolve("secret.properties"));
            secrets.put(POMERIUM_SHARED_SECRET.getName(), existingOrRandomSecret(existingSecrets, POMERIUM_SHARED_SECRET));
            secrets.put(POMERIUM_COOKIE_SECRET.getName(), existingOrRandomSecret(existingSecrets, POMERIUM_COOKIE_SECRET));
        }
        if (!(projectStack instanceof IdentityProjectStack)) {
            // the project stack's own Polaris admin client, with its own secret: not the env's, which every project stack made from the env would share.  In secret.properties,
            // as the TRE client's are, so that the env's POLARIS_ID and POLARIS_SECRET do not override it
            Map<String, String> admin = derived.computeIfAbsent("secret.properties", file -> new LinkedHashMap<>());
            admin.put(POLARIS_ID.getName(), projectStack.polarisAdminClient());
            admin.put(POLARIS_SECRET.getName(), adminSecretOf(projectStack, afonHome));
        }
        try {
            copyTree(envConfig, target);
            Map<String, Map<String, String>> plain = new LinkedHashMap<>(derived);
            plain.keySet().removeIf(ProjectStackEnv::isSecretFile);
            for (Map.Entry<String, Map<String, String>> file : plain.entrySet()) {
                append(target.resolve(file.getKey()), file.getValue());
            }
            moveDependentsAfterDerived(target, plain);
            writeSecretFiles(envConfig, target, derived);
            Files.copy(projectFile, target.resolve(FileProjectStackProvider.FILE), StandardCopyOption.REPLACE_EXISTING);
            if (projectStack instanceof TreProjectStack tre && tre.dataProviders().stream().anyMatch(provider -> provider.projectStack() != null)) {
                writeResolvedProviders(tre, target.resolve(FileProjectStackProvider.FILE));
            }
            Files.createDirectories(cdktfDir(afonHome, projectStack));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot configure project stack " + projectStack.id() + ": the config env is " + target, e);
        }
        return target;
    }

    private static boolean isSecretFile(String name) {
        return name.startsWith("secret") && name.endsWith(".properties");
    }

    /**
     * Writes the secrets of the project stack: those of the env, with what is derived.  The text is changed in memory, so that it is never on disk
     * if the env keeps its secrets in the store, where they are then those of the project stack's env, in the store of the cloud of the run.  Else
     * they are the secret files of its config dir, so written after its afon files, which say which of the two it is.
     */
    private static void writeSecretFiles(Path envConfig, Path target, Map<String, Map<String, String>> derived) throws IOException {
        Set<String> names = new LinkedHashSet<>(derived.keySet().stream().filter(ProjectStackEnv::isSecretFile).toList());
        // those that the env may have in the store, where they cannot be listed as files are
        Stream.of("", "-aws", "-azure", "-gcp").forEach(cloud -> names.add("secret" + cloud + ".properties"));
        try (Stream<Path> files = Files.list(envConfig)) {
            files.map(file -> file.getFileName().toString()).filter(ProjectStackEnv::isSecretFile).sorted().forEach(names::add);
        }
        SecretFiles secretFiles = new SecretFiles();
        boolean stored = secretFiles.isStored(target);
        for (String name : names) {
            Path source = envConfig.resolve(name);
            Map<String, String> properties = derived.get(name);
            if (properties == null && !stored && !secretFiles.isStored(envConfig)) {
                continue; // as it was copied, or not there
            }
            Optional<byte[]> content = secretFiles.find(source);
            if (content.isEmpty() && properties == null) {
                continue;
            }
            String text = content.map(bytes -> new String(bytes, StandardCharsets.UTF_8)).orElse("");
            if (stored && properties != null && name.equals("secret.properties")) {
                // which the store has even if this is the first configure here
                properties = keepingGenerated(properties, readProperties(target.resolve(name)));
            }
            if (properties != null) {
                text = movedAfterDerived(appended(text, properties), properties);
            }
            secretFiles.write(target.resolve(name), text, StandardCharsets.UTF_8);
            if (stored) {
                // of a run before the env kept its secrets in the store
                Files.deleteIfExists(target.resolve(name));
            }
        }
    }

    /** @return the derived secrets, with the random ones that the project stack has already in place of the new ones */
    private static Map<String, String> keepingGenerated(Map<String, String> derived, Properties existing) {
        Map<String, String> kept = new LinkedHashMap<>(derived);
        for (AfonProperty property : List.of(POMERIUM_SHARED_SECRET, POMERIUM_COOKIE_SECRET)) {
            String value = existing.getProperty(property.getName(), "").trim();
            if (!value.isEmpty()) {
                kept.replace(property.getName(), value);
            }
        }
        return kept;
    }

    private static Properties readProperties(Path file) {
        Properties properties = new Properties();
        try {
            // a secret file may be in the secret store rather than a file
            Optional<byte[]> content = isSecretFile(file.getFileName().toString())
                ? new SecretFiles().find(file)
                : Files.isRegularFile(file) ? Optional.of(Files.readAllBytes(file)) : Optional.empty();
            if (content.isPresent()) {
                properties.load(new StringReader(new String(content.get(), StandardCharsets.UTF_8)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
        return properties;
    }

    private static String existingOrRandomSecret(Properties existing, AfonProperty property) {
        String value = existing.getProperty(property.getName(), "").trim();
        if (!value.isEmpty()) {
            return value;
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    /**
     * @return the secret of the project stack's TRE client, which {@code project-secret} made in the project stack's {@code keys} dir, and which the identity is given
     * when the project stack is made in it: the TRE's JupyterHub and the gate in front of it sign members in with it
     * @throws ProjectStackException if there is none
     */
    static String clientSecretOf(TreProjectStack projectStack, Path afonHome) {
        return secretOf(projectStack, afonHome, "tre", "the TRE client " + projectStack.identity().treClient());
    }

    /**
     * @return the secret of the project stack's Polaris admin client, which {@code project-secret <id> polaris} made, and which the project stack's Polaris is bootstrapped
     * with and the central identity is given: for a Data Provider when its setup makes the client, for a TRE when {@code manage-identity create} does
     * @throws ProjectStackException if there is none
     */
    static String adminSecretOf(ProjectStack projectStack, Path afonHome) {
        return secretOf(projectStack, afonHome, "polaris", "the Polaris admin client " + projectStack.polarisAdminClient());
    }

    private static String secretOf(ProjectStack projectStack, Path afonHome, String client, String what) {
        Path file = FileProjectStackProvider.secretsDir(afonHome, projectStack.id().value()).resolve(client + ".secret");
        try {
            String secret = Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8).strip() : "";
            if (secret.isEmpty()) {
                throw new ProjectStackException(FileProjectStackProvider.FILE, List.of(String.format(
                    "no secret for %s: make it with afon-cli.sh project-secret %s %s, then configure the project stack again, as its config has it",
                    what, projectStack.id().value(), client)));
            }
            if (!SAFE_VALUE.matcher(secret).matches()) {
                throw new ProjectStackException(FileProjectStackProvider.FILE, List.of(String.format(
                    "the secret in %s has a character that a properties file sourced by a shell cannot hold: make another with project-secret --force", file)));
            }
            return secret;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the secret of " + what + " in " + file, e);
        }
    }

    /**
     * A Data Provider's Polaris is reached by the TREs that read its catalogs, so it admits their egress IPs, in addition to the addresses that its config
     * already allows, in {@code <CLOUD>_POLARIS_ALLOWED_CIDRS}, which the deploy and {@code polaris-whitelist} both restrict its ingress to.  With no TRE naming
     * it, the property is left as the config has it: a Polaris with none is open, as it is for any other stack, and is guarded by its token checks alone.
     */
    private static void admitTheTres(DataProjectStack data, Path afonHome, Properties env, Map<String, Map<String, String>> derived) {
        List<String> egress = TreEgress.of(afonHome, data);
        if (egress.isEmpty()) {
            return;
        }
        String property = data.cloud().name() + "_POLARIS_ALLOWED_CIDRS";
        Set<String> cidrs = new LinkedHashSet<>();
        for (String configured : env.getProperty(property, "").split(",")) {
            if (!configured.isBlank()) {
                cidrs.add(configured.trim());
            }
        }
        egress.forEach(ip -> cidrs.add(ip + "/32"));
        derived.computeIfAbsent("afon-" + data.cloud().toString().toLowerCase(Locale.ROOT) + ".properties", file -> new LinkedHashMap<>())
               .put(property, String.join(",", cidrs));
    }

    /**
     * Writes the catalogs that the project stack names of the Data Providers' project stacks as they were resolved, each in full, in the copy of the project stack
     * file that the config holds, as the record of what was deployed: the file is read where the Data Providers' project stacks are not looked up, ie by the
     * commands that run in the project stack's home, which then see what was deployed, not what the Data Providers' files say now.  The comments of the file
     * are lost in the copy.
     */
    private static void writeResolvedProviders(TreProjectStack projectStack, Path copy) throws IOException {
        Map<String, Object> root = new org.yaml.snakeyaml.Yaml(new org.yaml.snakeyaml.constructor.SafeConstructor(new org.yaml.snakeyaml.LoaderOptions()))
            .load(Files.readString(copy, StandardCharsets.UTF_8));
        List<Map<String, Object>> dataProviders = new ArrayList<>();
        for (TreProjectStack.DataProvider provider : projectStack.dataProviders()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", provider.id());
            entry.put("catalogUri", provider.catalogUri());
            entry.put("catalogName", provider.catalogName());
            entry.put("audience", provider.audience());
            entry.put("bucket", provider.bucket());
            entry.put("cloud", provider.cloud().toString().toLowerCase(java.util.Locale.ROOT));
            dataProviders.add(entry);
        }
        root.put("dataProviders", new LinkedHashMap<>(Map.of("defined", dataProviders)));
        org.yaml.snakeyaml.DumperOptions options = new org.yaml.snakeyaml.DumperOptions();
        options.setDefaultFlowStyle(org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK);
        options.setIndent(2);
        options.setIndicatorIndent(2);
        options.setIndentWithIndicator(true);
        Files.writeString(copy, "# The dataProviders are the catalogs that the project stack names of its Data Providers' project stacks, resolved by configure.\n"
                                + new org.yaml.snakeyaml.Yaml(options).dump(root), StandardCharsets.UTF_8);
    }

    /**
     * The identity project stack that a project stack names: where the kubeconfig of its cluster is, and its cloud.
     */
    record IdentityRef(Path kubeconfig, AfonCloud cloud) {
    }

    /**
     * @return the cluster of the identity project stack that the project stack names, where its stack writes the kubeconfig, or {@code null} if it names none
     * @throws ProjectStackException if the identity project stack has no file, or is not an identity project stack
     */
    static IdentityRef identityRef(ProjectStack projectStack, Path afonHome) {
        String id = projectStack.identityProjectStack();
        if (id == null) {
            return null;
        }
        FileProjectStackProvider provider = FileProjectStackProvider.forProjectStack(afonHome, id);
        if (!provider.exists()) {
            throw new ProjectStackException(FileProjectStackProvider.FILE, List.of(String.format(
                "identity.projectStack names %s, which has no file %s: make it first, as the project stack that deploys the central identity", id, provider.file())));
        }
        if (!(provider.getProjectStack() instanceof IdentityProjectStack identity)) {
            throw new ProjectStackException(FileProjectStackProvider.FILE, List.of(String.format(
                "identity.projectStack names %s, which is not an identity project stack", id)));
        }
        return new IdentityRef(cdktfDir(afonHome, identity).resolve("kube").resolve(identity.stack() + ".config"), identity.cloud());
    }

    /**
     * @return the properties of the config dir that the names of a project stack's resources are made from, with their references resolved
     */
    public static Properties envProperties(Path envConfig) {
        Properties properties = new FilePropertyProvider(envConfig.toString(), List.of("afon", "catalogs"), true).getProperties();
        // the database of the env's Keycloak, which is a secret, from which the identity project stack names a database of its own
        try {
            String url = new FilePropertyProvider(envConfig.toString(), List.of("afon", "secret"), true).getValue(AfonProperty.KEYCLOAK_DB_URL, "");
            if (url != null && !url.isBlank()) {
                properties.setProperty(AfonProperty.KEYCLOAK_DB_URL.getName(), url.trim());
            }
        } catch (RuntimeException e) {
            // an env with no secrets, or secrets that do not resolve, has no database to derive one from
        }
        return properties;
    }

    /** A line of a properties file that sets a property in terms of others, eg {@code AZURE_GITEA_BUCKET=${AZURE_STORAGE_ACCOUNT}-gitea}. */
    private static final Pattern DEPENDENT = Pattern.compile("^([A-Za-z0-9_]+)=(.*\\$\\{([A-Za-z0-9_.]+)}.*)$");

    /**
     * A shell sourcing a properties file evaluates {@code ${NAME}} where it reads it, so a property set in terms of one that is derived further down, in the
     * derived block, would see no value, or that of another file, while the Java side, which resolves the references after reading it all, would see the derived one.  Such a line is
     * therefore moved after the derived block, as are the lines set in terms of it.  A line below what it is set in terms of is left where it is: a derived
     * property that the env has is replaced in place.
     */
    private static void moveDependentsAfterDerived(Path configDir, Map<String, Map<String, String>> derived) throws IOException {
        for (Map.Entry<String, Map<String, String>> file : derived.entrySet()) {
            Path path = configDir.resolve(file.getKey());
            if (!Files.exists(path)) {
                continue;
            }
            String text = Files.readString(path, StandardCharsets.UTF_8);
            String moved = movedAfterDerived(text, file.getValue());
            if (!moved.equals(text)) {
                Files.writeString(path, moved, StandardCharsets.UTF_8);
            }
        }
    }

    private static String movedAfterDerived(String text, Map<String, String> derived) {
        List<String> lines = new ArrayList<>(text.lines().toList());
        List<String> moved = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>(derived.keySet());
        int index;
        while ((index = firstReadTooEarly(lines, moved, names, derived.keySet())) >= 0) {
            String line = lines.remove(index);
            moved.add(line);
            names.add(line.substring(0, line.indexOf('=')));
        }
        if (moved.isEmpty()) {
            return text;
        }
        lines.add("# --- Set in terms of the above, so moved after them ---");
        lines.addAll(moved);
        return String.join("\n", lines) + "\n";
    }

    /**
     * @return the index of the first line that is set in terms of one of the names before it is assigned, or -1 if there is none
     */
    private static int firstReadTooEarly(List<String> lines, List<String> moved, Set<String> names, Set<String> derived) {
        for (int i = 0; i < lines.size(); i++) {
            Matcher dependent = DEPENDENT.matcher(lines.get(i));
            if (!dependent.matches() || derived.contains(dependent.group(1))) {
                continue;
            }
            for (String name : names) {
                if (!dependent.group(2).contains("${" + name + "}")) {
                    continue;
                }
                String assignment = name + "=";
                if (Stream.concat(lines.subList(i + 1, lines.size()).stream(), moved.stream()).anyMatch(line -> line.startsWith(assignment))) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static void copyTree(Path from, Path to) throws IOException {
        Files.createDirectories(to);
        try (Stream<Path> paths = Files.walk(from)) {
            for (Path source : (Iterable<Path>) paths::iterator) {
                Path destination = to.resolve(from.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(destination);
                } else {
                    Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        }
    }

    private static void append(Path file, Map<String, String> properties) throws IOException {
        String text = Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        Files.writeString(file, appended(text, properties), StandardCharsets.UTF_8);
    }

    private static String appended(String text, Map<String, String> properties) {
        // what the env has of a property that is derived is replaced where it is, not left above a new one: a file with two lines for a key is read as
        // the last, which is not what it says, and a line that is set in terms of the property, ${NAME}, which the shell evaluates where it reads it, would
        // see it unset if it were taken out from above that line
        Replaced replaced = replaceAssignments(text, properties);
        Map<String, String> absent = replaced.absent();
        if (absent.isEmpty()) {
            return replaced.text();
        }
        StringBuilder block = new StringBuilder(replaced.text());
        block.append(replaced.text().endsWith("\n") || replaced.text().isEmpty() ? "" : "\n");
        block.append('\n').append(BLOCK_HEADER).append('\n');
        absent.forEach((name, value) -> block.append(name).append('=').append(value).append('\n'));
        return block.toString();
    }

    /**
     * @param text   the text, with the properties changed where they are assigned
     * @param absent the properties that the text did not assign, which are left to be written
     */
    record Replaced(String text, Map<String, String> absent) {
    }

    /**
     * @return the text with the line that first assigns each of the properties, {@code NAME=...}, which a properties file sourced by a shell has one to
     * a line, giving it the new value where it is, and the later lines that assign it taken out; the names that no line assigns are the absent ones
     */
    static Replaced replaceAssignments(String text, Map<String, String> properties) {
        Map<String, String> absent = new LinkedHashMap<>(properties);
        if (properties.isEmpty()) {
            return new Replaced(text, absent);
        }
        StringBuilder out = new StringBuilder();
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int equals = line.indexOf('=');
            String name = equals > 0 ? line.substring(0, equals) : null;
            boolean last = i == lines.length - 1;
            if (name != null && properties.containsKey(name)) {
                if (absent.remove(name) != null) {
                    out.append(name).append('=').append(properties.get(name)).append(last ? "" : "\n");
                }
                // else a later line for a property that is already given: left out
            } else {
                out.append(line).append(last ? "" : "\n");
            }
        }
        return new Replaced(out.toString(), absent);
    }

    /**
     * @return the afon home, {@link ConfigUtils#afonHome()}, as a path
     */
    public static Path defaultAfonHome() {
        return Path.of(ConfigUtils.afonHome());
    }
}
