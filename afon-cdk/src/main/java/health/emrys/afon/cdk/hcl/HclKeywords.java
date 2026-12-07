package health.emrys.afon.cdk.hcl;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes the quotes of the keywords and references that the HCL synthesis of cdktn quotes, which tofu deprecates: the
 * {@code provider} of a resource, the {@code when} and {@code on_failure} of a provisioner, and the entries of a {@code depends_on} or {@code ignore_changes}.  It expects quoted strings
 * that do not span lines, see {@link HclStrings}.
 */
public final class HclKeywords {

    private static final Pattern KEYWORD = Pattern.compile("^(\\s*(?:when|on_failure)\\s*=\\s*)\"(create|destroy|continue|fail)\"(\\s*)");
    private static final Pattern REFERENCES = Pattern.compile("\\s*(?:depends_on|ignore_changes)\\s*=\\s*\\[.*");
    private static final Pattern REFERENCE = Pattern.compile("\"([A-Za-z_][A-Za-z0-9_-]*(?:\\.[A-Za-z0-9_-]+|\\[[0-9]+])*)\"");
    private static final Pattern INDEX = Pattern.compile("\\[[0-9]+]");
    private static final Pattern HEREDOC = Pattern.compile(".*<<-?([A-Za-z_][A-Za-z0-9_-]*)");

    private static final Pattern RESOURCE = Pattern.compile("(resource|data) \".*");
    private static final Pattern PROVIDER = Pattern.compile("^(\\s*provider\\s*=\\s*)\"([A-Za-z_][A-Za-z0-9_-]*(?:\\.[A-Za-z_][A-Za-z0-9_-]*)?)\"(\\s*)");

    private HclKeywords() {
    }

    /**
     * @return the depth of braces after the line, those of its strings aside
     */
    private static int depthAfter(String line, int depth) {
        // not a regex, as one recurses over a long string, eg the values of a release, until the stack overflows
        boolean inString = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inString && c == '\\') {
                i++;
            } else if (c == '"') {
                inString = !inString;
            } else if (!inString && (c == '{' || c == '}')) {
                depth += c == '{' ? 1 : -1;
            }
        }
        return depth;
    }

    public static String unquote(String hcl) {
        List<String> result = new ArrayList<>();
        String heredoc = null;
        boolean inReferences = false;
        boolean inResource = false;
        int depth = 0;
        for (String line : hcl.split("\n", -1)) {
            if (heredoc != null) {
                result.add(line);
                if (line.trim().equals(heredoc)) {
                    heredoc = null;
                }
                continue;
            }
            Matcher opening = HEREDOC.matcher(line);
            if (opening.matches()) {
                heredoc = opening.group(1);
            }
            if (RESOURCE.matcher(line).matches()) {
                inResource = true;
                depth = 0;
            }
            // the provider of a resource, not a key of that name in one of its blocks or maps
            if (inResource && depth == 1) {
                line = PROVIDER.matcher(line).replaceAll("$1$2$3");
            }
            depth = depthAfter(line, depth);
            inResource = inResource && depth > 0;
            inReferences = inReferences || REFERENCES.matcher(line).matches();
            if (inReferences) {
                result.add(REFERENCE.matcher(line).replaceAll("$1"));
                // the list ends at a ] that is not that of an index
                inReferences = !INDEX.matcher(line).replaceAll("").contains("]");
            } else {
                result.add(KEYWORD.matcher(line).replaceAll("$1$2$3"));
            }
        }
        return String.join("\n", result);
    }
}
