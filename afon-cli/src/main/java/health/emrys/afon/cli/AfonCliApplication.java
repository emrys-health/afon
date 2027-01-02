package health.emrys.afon.cli;

import health.emrys.afon.ops.help.CommandHelp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;

import static health.emrys.afon.config.ConfigUtils.afonCkdtf;
import static health.emrys.afon.config.ConfigUtils.cloudPropertySet;
import static health.emrys.afon.config.ConfigUtils.cloudPropertyValue;
import static health.emrys.afon.config.ConfigUtils.configDir;

/**
 * Single executable entry point bundling all afon-ops commands. Dispatches
 * {@code java -jar afon-cli.jar <command> [args...]} to the matching afon-ops
 * {@code *Main} class, forwarding the remaining args to it unchanged.  A request for the help of a command never runs
 * it, unless running it is known to only print its help.
 */
@SpringBootApplication
public class AfonCliApplication {

    private static final Logger logger = LoggerFactory.getLogger(AfonCliApplication.class);

    /**
     * The commands that print their own help, wherever in their args it is asked for.
     */
    static final Set<String> COMMANDS_PRINTING_HELP = Set.of("manage-data", "manage-identity", "manage-project-stack", "manage-stack");

    /**
     * The script commands whose script, given {@code -h} alone, only prints its help.  A script is only to be added once it does, as a test checks, since any
     * other takes {@code -h} as an arg like any other, and runs.
     */
    static final Set<String> SCRIPTS_PRINTING_HELP = Set.of(
        "aws-ses-identity", "azure-identity-admin", "azure-login-oidc", "azure-roles", "cdktf-store", "config-secrets", "config-vault", "data-synthetic-ehr", "db-whitelist",
        "gitea-status", "github-cloud-env", "github-cloud-identity", "github-cloud-resources", "github-env-setup", "github-milestones", "github-secrets",
        "github-workflow", "logs-store", "project-pods", "project-secret", "project-smtp", "project-store", "signing-enforce-check", "signing-public-key",
        "signing-registry", "signing-report", "smoke-notebook", "smoke-signing", "smoke-test",
        "tofu-key");

    public static void main(String[] args) {
        new SpringApplicationBuilder(AfonCliApplication.class)
            .web(WebApplicationType.NONE)
            .run(args);
    }

    @Bean
    CommandLineRunner dispatch(OpsCommands opsCommands) {
        return args -> dispatch(opsCommands, args, AfonCliApplication::invoke);
    }

    /**
     * @param invoker what runs a command, given its class and args
     */
    static void dispatch(OpsCommands opsCommands, String[] args, BiConsumer<Class<?>, String[]> invoker) {
        if (args.length == 0 || isHelp(args[0])) {
            printUsage(opsCommands);
            return;
        }
        Class<?> target = opsCommands.resolve(args[0]);
        if (target == null) {
            if (args.length > 1 && isHelp(args[1])) {
                printFilterUsage(opsCommands, args[0]);
                return;
            }
            System.err.println("Unknown command: " + args[0]);
            printUsage(opsCommands);
            System.exit(1);
            return;
        }
        String[] commandArgs = Arrays.copyOfRange(args, 1, args.length);
        if (asksForHelp(commandArgs)) {
            help(target, commandArgs, invoker);
            return;
        }
        pinDirs();
        invoker.accept(target, commandArgs);
    }

    /**
     * Pins the config and cdktf dirs of this run, and logs them, so that the log of every run says which env it used.
     */
    private static void pinDirs() {
        try {
            logger.info("Using config dir {} and cdktf dir {}", configDir(), afonCkdtf());
        } catch (IllegalStateException e) {
            // not fatal here, as eg config-switch is how a broken symlink is fixed: a command that uses the dir fails
            logger.warn(e.getMessage());
        }
    }

    /**
     * @return whether help is asked for: as the first arg of the command, or by a flag among its later args, up to any {@code --}, after which the args are
     * not for the command, eg those of the command that {@code kube-exec} runs in a pod
     */
    private static boolean asksForHelp(String[] commandArgs) {
        if (commandArgs.length > 0 && isHelp(commandArgs[0])) {
            return true;
        }
        return Arrays.stream(commandArgs).takeWhile(arg -> !"--".equals(arg)).anyMatch(AfonCliApplication::isHelpFlag);
    }

    private static boolean isHelp(String arg) {
        return "help".equalsIgnoreCase(arg) || isHelpFlag(arg);
    }

    private static boolean isHelpFlag(String arg) {
        return "--help".equals(arg) || "-h".equals(arg);
    }

    /**
     * Prints the help of a command: its docs, see {@link CommandHelp}, when asked for as {@code afon-cli <command> -h} or if it cannot print its own; else
     * that which it prints itself, if it is known to do nothing else.  Any other command is not run.
     */
    private static void help(Class<?> target, String[] commandArgs, BiConsumer<Class<?>, String[]> invoker) {
        String name = OpsCommands.nameOf(target);
        Optional<String> doc = CommandHelp.find(name);
        if (doc.isPresent() && (isHelp(commandArgs[0]) || !COMMANDS_PRINTING_HELP.contains(name))) {
            System.out.println(doc.get());
        } else if (COMMANDS_PRINTING_HELP.contains(name)) {
            String[] forwarded = commandArgs.clone();
            if (isHelp(forwarded[0])) {
                forwarded[0] = "-h";
            }
            pinDirs();
            invoker.accept(target, forwarded);
        } else if (SCRIPTS_PRINTING_HELP.contains(name)) {
            pinDirs();
            // -h alone, as a script may act on any other arg
            invoker.accept(target, new String[]{"-h"});
        } else {
            System.out.println("Help not found for " + name + ".");
        }
    }

    /**
     * Handles {@code afon-cli <filter> -h}, eg {@code afon-cli config -h}: "config" is not itself a
     * command, but is a shared filter of several (config-status, config-switch, ...), so list those
     * instead of just failing with "Unknown command".
     */
    private static void printFilterUsage(OpsCommands opsCommands, String filter) {
        Set<String> matches = opsCommands.namesWithFilter(filter);
        if (matches.isEmpty()) {
            System.out.println("No commands found matching '" + filter + "'.");
            return;
        }
        System.out.println("Commands matching '" + filter + "':");
        matches.forEach(name -> System.out.println("  " + name));
    }

    private static void printUsage(OpsCommands opsCommands) {
        System.out.println("Usage: afon-cli <command> [args...]");
        System.out.println("Commands:");
        opsCommands.names().forEach(name -> System.out.println("  " + name));
        if (cloudPropertySet()){
            String cloud = cloudPropertyValue();
            System.out.println("Commands specific to cloud: " + cloud);
            opsCommands.names(cloud).forEach(name -> System.out.println("  " + name));
        }
    }

    /**
     * @return the message of the failure that is relevant to the user, without its stack trace: that of the exception,
     * unless it only wraps its cause, ie has no message or that of its cause, in which case that of the cause
     */
    static String userMessage(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause
               && (cause.getMessage() == null || cause.getMessage().isBlank()
                   || cause.getMessage().equals(cause.getCause().toString()))) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null || message.isBlank() ? cause.getClass().getSimpleName() : message;
    }

    private static void invoke(Class<?> target, String[] args) {
        try {
            Method main = target.getMethod("main", String[].class);
            main.invoke(null, (Object) args);
        } catch (InvocationTargetException e) {
            logger.error("Command {} failed", target.getSimpleName(), e.getCause());
            // printed as well as logged, as the console logging may be off, eg by default in the CLI
            System.err.println("Error: " + userMessage(e.getCause()));
            throw new RuntimeException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

}
