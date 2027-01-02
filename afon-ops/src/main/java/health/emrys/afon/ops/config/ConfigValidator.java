package health.emrys.afon.ops.config;

import java.io.StringReader;
import health.emrys.afon.config.SecretFiles;
import health.emrys.afon.cdk.StackComponent;
import health.emrys.afon.cdk.StackComponents;
import health.emrys.afon.cdk.StackDefinition;
import health.emrys.afon.cdk.StackDefinitions;
import health.emrys.afon.config.AfonCatalog;
import health.emrys.afon.config.AfonCatalogs;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.FilePropertyProvider;
import health.emrys.afon.config.StackComponentId;
import health.emrys.afon.config.annotations.RequiredBy;
import health.emrys.afon.config.StackId;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Validates a config dir against the {@link AfonProperty} declarations and the stacks.  Given a stack, what it requires is an error if
 * missing; else what any stack of the clouds requires is only a warning.  Missing files and catalogs sharing a bucket are always errors.
 */
public class ConfigValidator {

    public enum Severity {
        ERROR, WARNING, OPTIONAL
    }

    public record Result(Severity severity, String file, String message) {
    }

    private static final List<String> TYPES = List.of("afon", "secret", "catalogs");
    private static final String USERS = "users.csv";
    private static final String USERS_ACL = "users-acl.csv";
    private static final String WHITELIST = "whitelist.yaml";
    private static final Pattern CATALOG_KEY = Pattern.compile(
        "(AWS|AZURE|GCP)_(CATALOG_IDS|(CATALOG_NAME|CATALOG_TYPE|CATALOG_SOURCE|CATALOG_URI|CATALOG_AUDIENCE|BUCKET_NAME|ADMIN_GRANTS)_.+)");
    private static final Pattern REFERENCE = Pattern.compile("\\$\\{([A-Za-z0-9_.]+)}");
    private static final Pattern STORAGE_ACCOUNT = Pattern.compile("[a-z0-9]{3,24}");

    private final Path configDir;

    public ConfigValidator(Path configDir) {
        this.configDir = configDir;
    }

    /**
     * @param clouds the clouds whose config is validated, ignored if a stack is given, as it is of one
     * @param stack  the stack to validate for, or {@code null} for every stack of the clouds
     */
    public List<Result> validate(List<AfonCloud> clouds, @Nullable StackId stack) {
        List<AfonCloud> selected = stack != null ? List.of(stack.cloud()) : clouds;
        List<Result> results = new ArrayList<>();
        checkOtherFiles(results);
        Map<String, Properties> files = readFiles(selected, results);
        AfonPropertyProvider provider = new FilePropertyProvider(configDir.toString(), TYPES, true);
        Properties values;
        try {
            values = provider.getProperties();
        } catch (RuntimeException e) {
            results.add(new Result(Severity.ERROR, "afon.properties", "Cannot load the config: " + e.getMessage()));
            return results;
        }
        checkUnknown(files, results);
        Map<AfonCloud, List<AfonCatalog>> catalogs = catalogs(provider, selected, results);
        checkSharedBuckets(catalogs, results);
        checkNaming(selected, values, results);
        checkProperties(selected, stack, provider, values, catalogs, results);
        return results;
    }

    private void checkOtherFiles(List<Result> results) {
        for (String file : List.of(USERS, USERS_ACL)) {
            if (!Files.isRegularFile(configDir.resolve(file))) {
                results.add(new Result(Severity.ERROR, file, "Missing file"));
            }
        }
        if (!Files.isRegularFile(configDir.resolve(WHITELIST))) {
            results.add(new Result(Severity.WARNING, WHITELIST,
                                     "Missing file: run config-updates to create it from ALLOWED_DOMAINS_CSV, or copy it from the templates"));
        }
    }

    /** @return the content of the file, which for a secret file may be in the secret store, or empty if there is none */
    private static Optional<String> read(Path file) throws IOException {
        if (file.getFileName().toString().startsWith("secret")) {
            return new SecretFiles().content(file).map(content -> new String(content, StandardCharsets.ISO_8859_1));
        }
        return Files.isRegularFile(file) ? Optional.of(Files.readString(file, StandardCharsets.ISO_8859_1)) : Optional.empty();
    }

    private Map<String, Properties> readFiles(List<AfonCloud> clouds, List<Result> results) {
        List<String> names = new ArrayList<>();
        TYPES.forEach(type -> names.add(type + ".properties"));
        clouds.forEach(cloud -> TYPES.forEach(type -> names.add(type + "-" + cloud + ".properties")));
        Map<String, Properties> files = new LinkedHashMap<>();
        for (String name : names) {
            Path file = configDir.resolve(name);
            Properties properties = new Properties();
            try {
                Optional<String> content = read(file);
                if (content.isEmpty()) {
                    results.add(new Result(Severity.ERROR, name, "Missing file"));
                    continue;
                }
                properties.load(new StringReader(content.get()));
                files.put(name, properties);
            } catch (IOException | IllegalArgumentException e) {
                results.add(new Result(Severity.ERROR, name, "Cannot read the file: " + e.getMessage()));
            }
        }
        return files;
    }

    private void checkUnknown(Map<String, Properties> files, List<Result> results) {
        Set<String> known = AfonProperty.getAllNames();
        // a property that others refer to is one of the config's own variables
        Set<String> referenced = new HashSet<>();
        files.values().forEach(properties -> properties.stringPropertyNames().forEach(name -> {
            Matcher matcher = REFERENCE.matcher(properties.getProperty(name));
            while (matcher.find()) {
                referenced.add(matcher.group(1));
            }
        }));
        files.forEach((file, properties) -> new TreeSet<>(properties.stringPropertyNames()).stream()
            .filter(name -> !known.contains(name) && !CATALOG_KEY.matcher(name).matches() && !referenced.contains(name))
            .forEach(name -> results.add(new Result(Severity.WARNING, file, "Unknown property " + name))));
    }

    private Map<AfonCloud, List<AfonCatalog>> catalogs(AfonPropertyProvider provider, List<AfonCloud> clouds, List<Result> results) {
        Map<AfonCloud, List<AfonCatalog>> catalogs = new EnumMap<>(AfonCloud.class);
        try {
            AfonCatalogs all = new AfonCatalogs(provider);
            clouds.forEach(cloud -> catalogs.put(cloud, all.byCloud(cloud)));
        } catch (IllegalArgumentException e) {
            results.add(new Result(Severity.ERROR, "catalogs.properties", e.getMessage()));
        }
        return catalogs;
    }

    /**
     * Polaris rejects a catalog whose location overlaps that of another.  Glue catalogs are federated, so reuse the bucket of an external one.
     * The catalogs of a Data Provider are not of this stack, so they are not among those of {@link AfonCatalogs#byCloud}.
     */
    private void checkSharedBuckets(Map<AfonCloud, List<AfonCatalog>> catalogs, List<Result> results) {
        catalogs.forEach((cloud, ofCloud) -> ofCloud.stream()
            .filter(catalog -> !"glue".equals(catalog.type()))
            .filter(catalog -> catalog.bucketName() != null && !catalog.bucketName().isBlank())
            .collect(Collectors.groupingBy(catalog -> catalog.bucketName().trim(), TreeMap::new, Collectors.toList()))
            .forEach((bucket, sharing) -> {
                if (sharing.size() > 1) {
                    results.add(new Result(Severity.ERROR, "catalogs-" + cloud + ".properties",
                                             "Shared bucket " + bucket + ": catalogs "
                                             + sharing.stream().map(AfonCatalog::id).collect(Collectors.joining(","))));
                }
            }));
    }

    private void checkNaming(List<AfonCloud> clouds, Properties values, List<Result> results) {
        String account = value(values, AfonProperty.AZURE_STORAGE_ACCOUNT.getName());
        if (!clouds.contains(AfonCloud.AZURE) || account.isEmpty()) {
            return;
        }
        String file = fileOf(AfonProperty.AZURE_STORAGE_ACCOUNT);
        String env = value(values, AfonProperty.ENV_NAME.getName());
        if (!account.contains(env)) {
            results.add(new Result(Severity.WARNING, file, String.format(
                "AZURE_STORAGE_ACCOUNT %s should be specific to the env, eg ${ENV_NAME}afonstorage, as its name is unique across Azure", account)));
        }
        if (!STORAGE_ACCOUNT.matcher(account).matches()) {
            results.add(new Result(Severity.WARNING, file,
                                     "AZURE_STORAGE_ACCOUNT " + account + " must be 3 to 24 lowercase letters and digits"));
        }
    }

    private void checkProperties(List<AfonCloud> clouds, @Nullable StackId stack, AfonPropertyProvider provider, Properties values,
                                 Map<AfonCloud, List<AfonCatalog>> catalogs, List<Result> results) {
        Collection<StackDefinition> stacks = stack != null
            ? List.of(StackDefinitions.get(stack))
            : StackDefinitions.all().stream().filter(definition -> clouds.contains(definition.id().cloud())).toList();
        Set<StackComponentId> deployed = EnumSet.noneOf(StackComponentId.class);
        // the stacks that require each property, by property
        Map<AfonProperty, Set<String>> required = new EnumMap<>(AfonProperty.class);
        for (StackDefinition definition : stacks) {
            AfonCloud cloud = definition.id().cloud();
            Set<StackComponentId> components = EnumSet.noneOf(StackComponentId.class);
            for (StackComponent component : definition.componentsFor(provider)) {
                StackComponents.idOf(component).ifPresent(components::add);
            }
            deployed.addAll(components);
            Set<String> catalogTypes = catalogs.getOrDefault(cloud, List.of()).stream().map(AfonCatalog::type).collect(Collectors.toSet());
            for (AfonProperty property : AfonProperty.values()) {
                if (property.cloud().filter(of -> of != cloud).isPresent()) {
                    continue;
                }
                if (property.info().required()
                    || property.requiredBy().stream().anyMatch(rule -> applies(rule, cloud, components, catalogTypes, values))) {
                    required.computeIfAbsent(property, p -> new TreeSet<>()).add(definition.id().toString());
                }
            }
        }
        Severity severity = stack != null ? Severity.ERROR : Severity.WARNING;
        required.forEach((property, by) -> {
            if (value(values, property.getName()).isEmpty()) {
                results.add(new Result(severity, fileOf(property), String.format(
                    "%s is not set: %s, required by %s", property, property.info().value(), String.join(", ", by))));
            }
        });
        for (AfonProperty property : AfonProperty.values()) {
            if (isReported(property, clouds, deployed) && value(values, property.getName()).isEmpty()) {
                String defaultTo = property.info().defaultTo();
                results.add(new Result(Severity.OPTIONAL, fileOf(property), property + ": " + property.info().value()
                                                                              + (defaultTo.isEmpty() ? "" : " (default: " + defaultTo + ")")));
            }
        }
    }

    private static boolean isReported(AfonProperty property, List<AfonCloud> clouds, Set<StackComponentId> deployed) {
        StackComponentId[] usedBy = property.info().usedBy();
        return property.info().report()
               && !property.info().required()
               && property.requiredBy().isEmpty()
               && property.cloud().map(clouds::contains).orElse(true)
               && (usedBy.length == 0 || Arrays.stream(usedBy).anyMatch(deployed::contains));
    }

    private static boolean applies(RequiredBy rule, AfonCloud cloud, Set<StackComponentId> components, Set<String> catalogTypes, Properties values) {
        boolean has = Arrays.stream(rule.value()).anyMatch(components::contains);
        return has
               && (rule.unlessSet().isEmpty() || conditionValue(rule.unlessSet(), cloud, values).isEmpty())
               && (rule.unlessTrue().isEmpty() || !Boolean.parseBoolean(conditionValue(rule.unlessTrue(), cloud, values)))
               && (rule.whenSet().isEmpty() || !conditionValue(rule.whenSet(), cloud, values).isEmpty())
               && (rule.whenTrue().isEmpty() || Boolean.parseBoolean(conditionValue(rule.whenTrue(), cloud, values)))
               && (rule.whenCatalogType().length == 0 || Arrays.stream(rule.whenCatalogType()).anyMatch(catalogTypes::contains));
    }

    private static String conditionValue(String name, AfonCloud cloud, Properties values) {
        return value(values, name.replace("{CLOUD}", cloud.name()));
    }

    private static String value(Properties values, String name) {
        return values.getProperty(name, "").trim();
    }

    /**
     * @return the file that the property goes in
     */
    public static String fileOf(AfonProperty property) {
        return (property.info().secret() ? "secret" : "afon")
               + property.cloud().map(cloud -> "-" + cloud).orElse("") + ".properties";
    }
}
