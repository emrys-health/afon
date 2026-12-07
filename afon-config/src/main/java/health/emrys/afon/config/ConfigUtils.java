package health.emrys.afon.config;

import org.jspecify.annotations.NonNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static java.lang.String.format;
import static java.lang.System.getProperty;
import static java.lang.System.getenv;

/**
 *  Utility class to retrieve Afon runtime {@code afon.*} system properties,
 *  allowing these values to be overridden by the env counterparts {@code AFON_*}.
 */
public class ConfigUtils {

    /**
     * System env and property to retrieve Afon home dir
     */
    public static final String AFON_HOME_ENV = "AFON_HOME";
    public static final String AFON_HOME_PROPERTY = "afon.home";

    /**
     * System env and property to retrieve Afon cdktf dir
     */
    public static final String AFON_CDKTF_ENV = "AFON_CDKTF";
    public static final String AFON_CDKTF_PROPERTY = "afon.cdktf";

    /**
     * System env set by the launchers, which resolve the symlinked dirs once, when a command starts: the config dir that the
     * link pointed to, and the cdktf dir that its link pointed to, so that the commands that a command runs use the same ones.
     */
    public static final String AFON_CONFIG_DIR_ENV = "AFON_CONFIG_DIR";
    public static final String AFON_CONFIG_LINK_ENV = "AFON_CONFIG_LINK";
    public static final String AFON_CDKTF_PINNED_ENV = "AFON_CDKTF_PINNED";
    public static final String AFON_CDKTF_LINK_ENV = "AFON_CDKTF_LINK";

    /**
     * System property selecting Afon logging level
     */
    public static final String AFON_LOGGING_ENV = "AFON_LOGGING";
    public static final String AFON_LOGGING_PROPERTY = "afon.logging";

    /**
     * System property selecting Afon logging console level
     */
    public static final String AFON_LOGGING_FILE_ENV = "AFON_LOGGING_FILE";
    public static final String AFON_LOGGING_FILE_PROPERTY = "afon.logging.file";
    public static final String DEFAULT_LOG_FILE = "afon.log";
    public static final String AFON_LOGGING_CONSOLE_ENV = "AFON_LOGGING_CONSOLE";
    public static final String AFON_LOGGING_CONSOLE_PROPERTY = "afon.logging.console";

    /**
     * System property selecting a cloud provider
     */
    public static final String AFON_CLOUD_ENV = "AFON_CLOUD";
    public static final String AFON_CLOUD_PROPERTY = "afon.cloud";

    /**
     * System property {@link #AFON_CLOUD_PROPERTY} value for selecting all cloud providers.
     * The following will obtain the same result:
     * - Setting a blank value
     * - Not setting the system property
     */
    public static final String CLOUD_ALL = "ALL";

    /**
     * The file with the whitelist of domains.
     */
    public static final String WHITELIST_FILE = "whitelist.yaml";

    /**
     * Returns the Afon home dir specified by env {@link #AFON_HOME_ENV} or system property {@link #AFON_HOME_PROPERTY}.
     * If none found, it defaults to $HOME/.afon
     *
     * @return the afon home dir
     */
    public static @NonNull String afonHome() {
        return envOrProperty(getenv(AFON_HOME_ENV), getProperty(AFON_HOME_PROPERTY, format("%s/%s", getenv("HOME"), ".afon")));
    }

    /**
     * Returns the Afon cdktf dir specified by env {@link #AFON_CDKTF_ENV} or system property {@link #AFON_CDKTF_PROPERTY}.
     * If none found, it defaults to {@link #afonHome()}/cdktf.  If that is a symlink, as an env switch makes it, the dir it
     * points to is returned, see {@link #pinned(String)}.
     *
     * @return the afon cdktf dir
     * @throws IllegalStateException if it is a symlink pointing nowhere
     */
    public static @NonNull String afonCkdtf() {
        String named = namedCdktf();
        return named.equals(getenv(AFON_CDKTF_PINNED_ENV)) ? named : pinned(named);
    }

    /**
     * @return the afon cdktf dir as named, ie not resolved if it is a symlink, which is what an env switch re-points
     */
    public static @NonNull String cdktfLink() {
        String named = namedCdktf();
        String link = getenv(AFON_CDKTF_LINK_ENV);
        return link != null && named.equals(getenv(AFON_CDKTF_PINNED_ENV)) ? link : named;
    }

    private static @NonNull String namedCdktf() {
        return envOrProperty(getenv(AFON_CDKTF_ENV), getProperty(AFON_CDKTF_PROPERTY, format("%s/%s", afonHome(), "cdktf")));
    }

    /**
     * Returns the Afon cloud specified by env {@link #AFON_CLOUD_ENV} or system property {@link #AFON_CLOUD_PROPERTY}.
     * If none found, it defaults to "".
     *
     * @return the afon cloud
     */
    public static @NonNull String afonCloud() {
        return envOrProperty(getenv(AFON_CLOUD_ENV), getProperty(AFON_CLOUD_PROPERTY, ""));
    }

    /**
     * Returns the logging level specified by env {@link #AFON_LOGGING_ENV} or by system property {@link #AFON_LOGGING_PROPERTY}.
     * If none found, it defaults to INFO.
     *
     * @return the afon logging level
     */
    public static @NonNull String afonLoggingLevel() {
        return envOrProperty(getenv(AFON_LOGGING_ENV), getProperty(AFON_LOGGING_PROPERTY, "INFO"));
    }

    /**
     * Returns the name of the log file, in {@code $AFON_HOME/logs}, specified by env {@link #AFON_LOGGING_FILE_ENV} or by
     * system property {@link #AFON_LOGGING_FILE_PROPERTY}, defaulting to {@link #DEFAULT_LOG_FILE}.
     *
     * @return the log file name
     * @throws IllegalArgumentException if it is not a file name, ie it has a directory in it
     */
    public static @NonNull String loggingFile() {
        String name = envOrProperty(getenv(AFON_LOGGING_FILE_ENV), getProperty(AFON_LOGGING_FILE_PROPERTY, DEFAULT_LOG_FILE));
        return requireLogFileName(name.isBlank() ? DEFAULT_LOG_FILE : name);
    }

    /**
     * @return the name if it is a file name, never a path
     * @throws IllegalArgumentException if it has a directory in it, or is {@code .} or {@code ..}
     */
    public static @NonNull String requireLogFileName(@NonNull String name) {
        if (name.contains("/") || name.contains("\\") || name.equals(".") || name.equals("..")) {
            throw new IllegalArgumentException(format("Log file '%s' is not a file name: it is a file in %s/logs, never a path", name, afonHome()));
        }
        return name;
    }

    /**
     * Returns the logging level specified by env {@link #AFON_LOGGING_CONSOLE_ENV} or by system property  {@link #AFON_LOGGING_CONSOLE_PROPERTY}.
     * If none found, it defaults to OFF.
     *
     * @return the afon logging console level
     */
    public static @NonNull String afonLoggingConsoleLevel() {
        return envOrProperty(getenv(AFON_LOGGING_CONSOLE_ENV), getProperty(AFON_LOGGING_CONSOLE_PROPERTY, "OFF"));
    }

    /**
     * Returns the config dir located in {@link #afonHome()}/config.  If that is a symlink, as an env switch makes it, the dir
     * it points to is returned, see {@link #pinned(String)}.
     *
     * @return the config dir
     * @throws IllegalStateException if it is a symlink pointing nowhere
     */
    public static @NonNull String configDir() {
        String link = configLink();
        String inherited = getenv(AFON_CONFIG_DIR_ENV);
        return inherited != null && link.equals(getenv(AFON_CONFIG_LINK_ENV)) ? inherited : pinned(link);
    }

    /**
     * @return the config dir as named, ie not resolved if it is a symlink, which is what an env switch re-points
     */
    public static @NonNull String configLink() {
        return format("%s/%s", afonHome(), "config");
    }

    private static final Map<String, String> PINNED = new ConcurrentHashMap<>();

    /**
     * Resolves a symlinked dir once, and returns the same dir for the life of the JVM, so that an env switch made by another
     * session, which re-points the symlink, does not affect a command that is running.  A dir that is not a symlink is
     * returned as named.
     */
    private static @NonNull String pinned(@NonNull String dir) {
        String real = PINNED.computeIfAbsent(dir, named -> {
            Path path = Path.of(named);
            if (!Files.isSymbolicLink(path)) {
                return null; // not pinned, as it may be made a symlink later
            }
            try {
                return path.toRealPath().toString();
            } catch (IOException e) {
                throw new IllegalStateException(format("%s is a symlink to a dir that cannot be resolved. Fix or recreate the symlink target.", named), e);
            }
        });
        return real != null ? real : dir;
    }

    /**
     * Returns the dir holding the stack dirs, located in {@link #afonCkdtf()}/stacks
     *
     * @return the stacks dir
     */
    public static @NonNull String stacksDir() {
        return format("%s/stacks", afonCkdtf());
    }

    /**
     * Returns the stack dir located in {@link #stacksDir()}/{@link StackId}, eg {@code stacks/<stack-id>}
     *
     * @param stackId the {@link StackId}
     * @return the stack dir
     */
    public static @NonNull String stackDir(StackId stackId) {
        return format("%s/%s", stacksDir(), stackId);
    }

    /**
     * Returns the tfState path located in {@link #afonCkdtf()}/terraform.{@link StackId}.tfstate,
     * eg {@code terraform.<stack-id>.tfstate}
     *
     * @param stackId the {@link StackId}
     * @return the tfState path
     */
    public static @NonNull String tfStatePath(StackId stackId) {
        return format("%s/terraform.%s.tfstate", afonCkdtf(), stackId);
    }

    /**
     * Returns the kubeconfig path located in {@link #afonCkdtf()}/kube/{@link StackId}.config,
     * eg {@code kube/<stack-id>.config}, which the stack's own kubectl and helm commands use,
     * so that they never act on the cluster of another stack.
     *
     * @param stackId the {@link StackId}
     * @return the kubeconfig path
     */
    public static @NonNull String kubeConfigPath(StackId stackId) {
        return format("%s/kube/%s.config", afonCkdtf(), stackId);
    }

    public static final String AFON_STACK_ENV      = "AFON_STACK";
    public static final String AFON_STACK_PROPERTY = "afon.stack";

    /**
     * Returns the kubeconfig that the ops tools (smoke tests, notebooks) act through: the file of {@code KUBECONFIG} if
     * it is set, which must be a single path, as the stacks write one kubeconfig each and the tools do not merge several,
     * as kubectl does, else that of the stack given by env {@link #AFON_STACK_ENV} or system property {@link #AFON_STACK_PROPERTY},
     * ie {@link #kubeConfigPath(StackId)}, else that of the stack deployed last, which {@link #currentKubeConfigPath()} links to, saying so on the standard error, once.
     * The default {@code ~/.kube/config} is never used, as it may name any cluster.
     *
     * @throws IllegalStateException    if none is set, and no stack has been deployed
     * @throws IllegalArgumentException if {@code KUBECONFIG} is a list of paths
     */
    public static @NonNull String opsKubeConfigPath() {
        String kubeConfig = getenv("KUBECONFIG");
        if (kubeConfig != null && !kubeConfig.isBlank()) {
            return requireSingleKubeConfig(kubeConfig);
        }
        String stack = envOrProperty(getenv(AFON_STACK_ENV), getProperty(AFON_STACK_PROPERTY, ""));
        if (stack == null || stack.isBlank()) {
            return lastDeployedKubeConfig();
        }
        return kubeConfigPath(StackId.parse(stack.trim()));
    }

    private static final java.util.concurrent.atomic.AtomicBoolean SAID_LAST_STACK = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * @return the kubeconfig that {@link #currentKubeConfigPath()} links to, that of the stack deployed last, which is said once on the standard error, so that it is
     * never a surprise which cluster is acted on
     * @throws IllegalStateException if there is none
     */
    private static @NonNull String lastDeployedKubeConfig() {
        java.nio.file.Path current = java.nio.file.Path.of(currentKubeConfigPath());
        if (!java.nio.file.Files.isRegularFile(current)) {
            throw new IllegalStateException(format(
                "No cluster to act on: set KUBECONFIG, or %s (or give --stack to afon-cli.sh) to the id of the stack, eg aws-full, whose kubeconfig is %s/kube/<stack-id>.config",
                AFON_STACK_ENV, afonCkdtf()));
        }
        java.nio.file.Path kubeConfig;
        try {
            kubeConfig = current.toRealPath();
        } catch (java.io.IOException e) {
            kubeConfig = current;
        }
        if (SAID_LAST_STACK.compareAndSet(false, true)) {
            System.err.printf("No KUBECONFIG, --stack or %s: acting on the cluster of the stack deployed last, %s%n", AFON_STACK_ENV,
                              kubeConfig.getFileName().toString().replaceFirst("\\.config$", ""));
        }
        return kubeConfig.toString();
    }

    /**
     * @return the value of {@code KUBECONFIG} if it is a single path
     * @throws IllegalArgumentException if it is a list of paths, ie has a {@link java.io.File#pathSeparator}, which is not
     *                                  supported: set it to the one kubeconfig of the stack
     */
    public static @NonNull String requireSingleKubeConfig(@NonNull String kubeConfig) {
        if (kubeConfig.contains(java.io.File.pathSeparator)) {
            throw new IllegalArgumentException(format(
                "KUBECONFIG '%s' is a list of paths: only a single kubeconfig is supported, set it to that of the stack, eg %s/kube/<stack-id>.config",
                kubeConfig, afonCkdtf()));
        }
        return kubeConfig.trim();
    }

    /**
     * Makes the stack the one whose cluster the ops tools of this JVM act on, ie sets system property
     * {@link #AFON_STACK_PROPERTY}, as a run of {@code manage-stack} acts on its stack's cluster, whichever cluster any
     * other kubeconfig names.  {@code KUBECONFIG} and {@link #AFON_STACK_ENV}, if set, still win.  Does nothing for
     * {@code <cloud>-all}, which is no stack.
     */
    public static void useStack(@NonNull StackId stackId) {
        if (!stackId.isAll()) {
            System.setProperty(AFON_STACK_PROPERTY, stackId.toString());
        }
    }

    /**
     * Returns the path of the symlink to the kubeconfig of the stack deployed last, for the convenience of users, ie
     * {@code export KUBECONFIG=$AFON_CDKTF/kube/current.config}.  Nothing depends on it.
     *
     * @return the path of the current kubeconfig link
     */
    public static @NonNull String currentKubeConfigPath() {
        return format("%s/kube/current.config", afonCkdtf());
    }

    /**
     * Returns the legacy stack dir located in {@link #stacksDir()}/{@link AfonCloud}, shared by all the stacks
     * of the cloud before each stack had its own, see {@link #stackDir(StackId)}.
     *
     * @param cloud the {@link AfonCloud}
     * @return the legacy stack dir
     */
    public static @NonNull String legacyStackDir(AfonCloud cloud) {
        return format("%s/%s", stacksDir(), cloud);
    }

    /**
     * Returns the legacy tfState path located in {@link #afonCkdtf()}/terraform.{@link AfonCloud}.tfstate,
     * shared by all the stacks of the cloud before each stack had its own, see {@link #tfStatePath(StackId)}.
     *
     * @param cloud the {@link AfonCloud}
     * @return the legacy tfState path
     */
    public static @NonNull String legacyTfStatePath(AfonCloud cloud) {
        return format("%s/terraform.%s.tfstate", afonCkdtf(), cloud);
    }

    /**
     * Checks if system property {@link #AFON_CLOUD_PROPERTY} is set.
     * @return true if property value is not null, not blank and not equal (ignoring case) to {@link #CLOUD_ALL}.
     */
    public static boolean cloudPropertySet() {
        String value = getProperty(AFON_CLOUD_PROPERTY);
        return value != null && !value.isBlank() && !value.equalsIgnoreCase(CLOUD_ALL);
    }

    /**
     * Return system property {@link #AFON_CLOUD_PROPERTY}.
     * @return the property, whose value must be checked by {@link #cloudPropertySet()}.
     */
    public static String cloudPropertyValue() {
        return getProperty(AFON_CLOUD_PROPERTY);
    }

    /**
     * Return env is not {@code null}, else the property, which is assumed to be not {@code null}.
     *
     * @param env
     * @param property
     * @return
     */
    static @NonNull String envOrProperty(String env, String property) {
        return ( env != null ) ? env : property;
    }

    public static @NonNull AfonCatalog cloudToCatalog(AfonCloud cloud, AfonCatalogs catalogs) {
        return catalogs.get(cloud.toString());
    }
}
