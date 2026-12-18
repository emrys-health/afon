package health.emrys.afon.cdk;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * The admins of a cluster that {@code <CLOUD>_CLUSTER_ADMINS} lists, besides the identity that deploys it.
 */
public final class ClusterAdmins {

    private ClusterAdmins() {
    }

    /**
     * @param value the property, a list separated by commas: a name may have spaces, eg the display name of a group
     * @return the entries in order, without blanks or repeats; none for a blank or {@code null} value
     */
    public static List<String> parse(String value) {
        if (value == null) {
            return List.of();
        }
        return List.copyOf(new LinkedHashSet<>(Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList()));
    }

    /** @return the name as a part of the id of a resource, which has only letters, digits, hyphens and underscores */
    public static String resourceId(String name) {
        return name.replaceAll("[^A-Za-z0-9_-]+", "-").replaceAll("^-+|-+$", "");
    }
}
