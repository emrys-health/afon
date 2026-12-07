package health.emrys.afon.cdk.hcl;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes as attributes what the HCL synthesis of cdktn writes as blocks, though they are attributes of the helm provider 3:
 * the {@code kubernetes} and {@code exec} of the provider, and the {@code set}s of a release, which are one list.  The JSON
 * syntax takes either, hence only the HCL needs it.  It expects quoted strings that do not span lines, see {@link HclStrings}.
 */
public final class HclHelmAttributes {

    private static final Pattern TOP_LEVEL = Pattern.compile("(provider|resource|data|terraform|locals|output|variable|module|import) .*|(terraform|locals|import)\\{.*");
    private static final Pattern PROVIDER_BLOCK = Pattern.compile("(\\s*)(kubernetes|exec) \\{");
    private static final Pattern HEREDOC = Pattern.compile(".*<<-?([A-Za-z_][A-Za-z0-9_-]*)");

    private HclHelmAttributes() {
    }

    public static String apply(String hcl) {
        List<String> result = new ArrayList<>();
        List<String> sets = new ArrayList<>();
        int setsAt = -1;
        String block = "";
        String heredoc = null;
        boolean inSet = false;
        for (String line : hcl.split("\n", -1)) {
            String trimmed = line.trim();
            if (heredoc != null) {
                (inSet ? sets : result).add(line);
                if (trimmed.equals(heredoc)) {
                    heredoc = null;
                }
                continue;
            }
            if (TOP_LEVEL.matcher(line).matches()) {
                setsAt = addSets(result, sets, setsAt);
                block = line;
            }
            Matcher opening = HEREDOC.matcher(line);
            if (opening.matches()) {
                heredoc = opening.group(1);
            }
            boolean release = block.startsWith("resource \"helm_release\"");
            if (release && !inSet && trimmed.equals("set {")) {
                inSet = true;
                setsAt = setsAt < 0 ? result.size() : setsAt;
                sets.add("{");
            } else if (inSet && trimmed.equals("}")) {
                inSet = false;
                sets.add("},");
            } else if (inSet) {
                sets.add(line);
            } else {
                Matcher provider = PROVIDER_BLOCK.matcher(line);
                result.add(block.startsWith("provider \"helm\"") && provider.matches()
                           ? provider.group(1) + provider.group(2) + " = {" : line);
            }
        }
        addSets(result, sets, setsAt);
        return String.join("\n", result);
    }

    /**
     * Adds the sets of a release, where the first of them was.
     *
     * @return -1, as there are none left to add
     */
    private static int addSets(List<String> result, List<String> sets, int at) {
        if (at >= 0) {
            List<String> attribute = new ArrayList<>();
            attribute.add("set = [");
            attribute.addAll(sets);
            attribute.add("]");
            result.addAll(at, attribute);
            sets.clear();
        }
        return -1;
    }
}
