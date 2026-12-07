package health.emrys.afon.cdk.hcl;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Escapes the line breaks of the quoted strings of HCL, which cannot span lines: the HCL synthesis of cdktn writes them as
 * they are, eg those of the commands of the provisioners.  The heredocs, which can, and what is between the strings are left
 * as they are.
 */
public final class HclStrings {

    private static final Pattern HEREDOC = Pattern.compile("<<-?([A-Za-z_][A-Za-z0-9_-]*)\r?\n");

    /**
     * A quoted string, or the template of an interpolation or directive in one, with the depth of the braces open in it.
     */
    private static final class Context {
        private final boolean string;
        private int braces;

        private Context(boolean string) {
            this.string = string;
        }
    }

    private HclStrings() {
    }

    public static String escapeLineBreaks(String hcl) {
        StringBuilder escaped = new StringBuilder(hcl.length());
        Deque<Context> contexts = new ArrayDeque<>();
        Matcher heredoc = HEREDOC.matcher(hcl);
        int i = 0;
        while (i < hcl.length()) {
            char c = hcl.charAt(i);
            Context context = contexts.peek();
            if (context != null && context.string) {
                if (c == '\\' && i + 1 < hcl.length()) {
                    escaped.append(c).append(hcl.charAt(i + 1));
                    i += 2;
                    continue;
                }
                if (hcl.startsWith("$${", i) || hcl.startsWith("%%{", i)) {
                    // a literal ${ or %{
                    escaped.append(hcl, i, i + 3);
                    i += 3;
                    continue;
                }
                if (hcl.startsWith("${", i) || hcl.startsWith("%{", i)) {
                    contexts.push(new Context(false));
                    escaped.append(hcl, i, i + 2);
                    i += 2;
                    continue;
                }
                if (c == '"') {
                    contexts.pop();
                }
                escaped.append(c == '\n' ? "\\n" : c == '\r' ? "\\r" : String.valueOf(c));
                i++;
                continue;
            }
            if (c == '<' && heredoc.region(i, hcl.length()).lookingAt()) {
                Matcher end = Pattern.compile("(?m)^[ \t]*" + Pattern.quote(heredoc.group(1)) + "[ \t]*$").matcher(hcl);
                int to = end.find(heredoc.end()) ? end.end() : hcl.length();
                escaped.append(hcl, i, to);
                i = to;
                continue;
            }
            if (c == '#' || hcl.startsWith("//", i)) {
                int to = hcl.indexOf('\n', i);
                to = to < 0 ? hcl.length() : to;
                escaped.append(hcl, i, to);
                i = to;
                continue;
            }
            if (c == '"') {
                contexts.push(new Context(true));
            } else if (context != null && c == '{') {
                context.braces++;
            } else if (context != null && c == '}') {
                if (context.braces == 0) {
                    contexts.pop();
                } else {
                    context.braces--;
                }
            }
            escaped.append(c);
            i++;
        }
        return escaped.toString();
    }
}
