package health.emrys.afon.cdk.azure;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Finds the object ids of the users, groups and service principals that {@code AZURE_CLUSTER_ADMINS} names, with the {@code az} login, as
 * {@code scripts/azure/identity-admin.sh} finds the object id of a deployer.
 */
public final class AzurePrincipals {

    private static final Pattern GUID = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /** Runs {@code az} with the arguments: what it printed, or empty if it failed or printed nothing. */
    public interface Az extends Function<List<String>, Optional<String>> {
    }

    private AzurePrincipals() {
    }

    /**
     * @param names the entries of {@code AZURE_CLUSTER_ADMINS}
     * @return the object id of each, without repeats: a name that is one already is not looked up
     * @throws IllegalStateException if a name is of none, or of more than one user or group
     */
    public static List<String> objectIds(List<String> names, Az az) {
        Set<String> ids = new LinkedHashSet<>();
        for (String name : names) {
            ids.add(GUID.matcher(name).matches() ? name.toLowerCase(java.util.Locale.ROOT) : objectId(name, az));
        }
        return new ArrayList<>(ids);
    }

    private static String objectId(String name, Az az) {
        // a user by its user principal name, else, for a guest, whose user principal name is of the form name_domain#EXT#@tenant, by its email
        Optional<String> id = single(az.apply(List.of("ad", "user", "show", "--id", name, "--query", "id", "-o", "tsv")));
        if (id.isEmpty() && name.contains("@")) {
            List<String> ids = lines(az.apply(List.of("ad", "user", "list", "--filter", "mail eq '" + name.replace("'", "''") + "'", "--query", "[].id", "-o", "tsv")));
            if (ids.size() > 1) {
                throw new IllegalStateException("AZURE_CLUSTER_ADMINS has '" + name + "', the email of more than one user: give its user principal name or object id");
            }
            id = ids.stream().findFirst();
        }
        // else a service principal by its client id, else a group by its display name
        if (id.isEmpty()) {
            id = single(az.apply(List.of("ad", "sp", "show", "--id", name, "--query", "id", "-o", "tsv")));
        }
        if (id.isEmpty()) {
            List<String> ids = lines(az.apply(List.of("ad", "group", "list", "--display-name", name, "--query", "[].id", "-o", "tsv")));
            if (ids.size() > 1) {
                throw new IllegalStateException("AZURE_CLUSTER_ADMINS has '" + name + "', the display name of more than one group: give the object id of the one");
            }
            id = ids.stream().findFirst();
        }
        return id.orElseThrow(() -> new IllegalStateException(
            "AZURE_CLUSTER_ADMINS has '" + name + "', which is not a user, group or service principal that the az login can find: give a user principal name or email, "
            + "the display name of a group, a client id or an object id"));
    }

    private static Optional<String> single(Optional<String> output) {
        return lines(output).stream().findFirst();
    }

    private static List<String> lines(Optional<String> output) {
        return output.map(text -> Arrays.stream(text.split("\\R")).map(String::trim).filter(line -> !line.isEmpty()).toList()).orElse(List.of());
    }

    /** @return the {@code az} of the machine, which is signed in to the subscription of the stack */
    public static Az cli() {
        return arguments -> {
            List<String> command = new ArrayList<>();
            command.add("az");
            command.addAll(arguments);
            try {
                Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                if (!process.waitFor(60, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    return Optional.empty();
                }
                return process.exitValue() == 0 ? Optional.of(output) : Optional.empty();
            } catch (IOException e) {
                throw new IllegalStateException("Cannot run az, to find the object ids of AZURE_CLUSTER_ADMINS: is it installed and logged in?", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            }
        };
    }
}
