package health.emrys.afon.cdk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Takes the secret values out of a synthesised plan, {@code cdk.tf.json}: the data of its Kubernetes secrets, and any value that holds the
 * value of a secret property, become sensitive variables.  Their values are kept in memory only, see {@link ComposedStack#planVariables}.  The
 * name of each variable is that of its place in the plan, so that a later synthesis gives the values of an earlier plan.
 */
final class PlanSecrets {

    /** A template of tofu that is not escaped, ie one that it works out */
    private static final Pattern INTERPOLATION = Pattern.compile("(?<!\\$)\\$\\{|(?<!%)%\\{");

    /** The names of the secret properties that are secrets themselves, rather than eg user names, which the secret files also hold */
    private static final Pattern SECRET_NAME = Pattern.compile(".*(PASSWORD|SECRET|TOKEN|CREDENTIALS|CONNECTION_STRING|(^|_)KEY(_|$)).*");

    /** Shorter values are found in too much that is not secret */
    private static final int MIN_LENGTH = 6;

    /** What the names of the variables start with */
    static final String VARIABLE_PREFIX = "afon_secret_";

    private final List<String>        secrets;
    private final Map<String, String> variables = new LinkedHashMap<>();

    private PlanSecrets(List<String> secrets) {
        this.secrets = secrets;
    }

    /** @return the values of the secret properties */
    static List<String> secretValues(AfonPropertyProvider properties) {
        List<String> values = new ArrayList<>();
        for (AfonProperty property : AfonProperty.values()) {
            if (property.info().secret() && SECRET_NAME.matcher(property.getName()).matches()) {
                String value = properties.getValue(property, "").trim();
                if (value.length() >= MIN_LENGTH) {
                    values.add(value);
                }
            }
        }
        return values;
    }

    /**
     * @return the values of the variables that the plan now names, by variable name
     * @throws IllegalStateException if a secret value is where a variable cannot replace it, ie in a template that tofu works out
     */
    static Map<String, String> seal(Path stackDir, List<String> secrets) throws IOException {
        Path plan = stackDir.resolve("cdk.tf.json");
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode root = (ObjectNode) mapper.readTree(plan.toFile());
        PlanSecrets sealed = new PlanSecrets(secrets);
        for (String section : List.of("resource", "data", "provider", "module", "output", "locals")) {
            if (root.has(section)) {
                sealed.walk(root.get(section), section, false);
            }
        }
        if (!sealed.variables.isEmpty()) {
            ObjectNode declared = root.has("variable") ? (ObjectNode) root.get("variable") : root.putObject("variable");
            sealed.variables.keySet().forEach(name -> declared.putObject(name).put("type", "string").put("sensitive", true));
            mapper.writerWithDefaultPrettyPrinter().writeValue(plan.toFile(), root);
        }
        return sealed.variables;
    }

    private void walk(JsonNode node, String path, boolean secretData) {
        if (node instanceof ObjectNode object) {
            List<String> names = new ArrayList<>();
            object.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                String childPath = path + "." + name;
                boolean childIsSecret = secretData || childPath.matches("resource\\.kubernetes_secret(_v1)?\\.[^.]+\\.(binary_)?data")
                                        || childPath.matches("resource\\.helm_release\\.[^.]+\\.set_sensitive\\.(\\d+\\.)?value");
                JsonNode child = object.get(name);
                if (child.isTextual()) {
                    String variable = replacement(child.asText(), childPath, childIsSecret);
                    if (variable != null) {
                        object.put(name, variable);
                        if (path.startsWith("output.")) {
                            object.put("sensitive", true);
                        }
                    }
                } else {
                    walk(child, childPath, childIsSecret);
                }
            }
        } else if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                JsonNode child = array.get(i);
                if (child.isTextual()) {
                    String variable = replacement(child.asText(), path + "." + i, secretData);
                    if (variable != null) {
                        array.set(i, array.textNode(variable));
                    }
                } else {
                    walk(child, path + "." + i, secretData);
                }
            }
        }
    }

    /** @return the reference to the variable that replaces the value at the path, or null if it is kept */
    private String replacement(String value, String path, boolean secretData) {
        // the value as tofu reads it, which is how a variable takes it, whereas the plan is a template
        String literal = value.replace("$${", "${").replace("%%{", "%{");
        boolean holds = secrets.stream().anyMatch(literal::contains);
        if (!holds && (!secretData || value.isEmpty())) {
            return null;
        }
        if (INTERPOLATION.matcher(value).find()) {
            if (holds) {
                throw new IllegalStateException("A secret value is in " + path + " of the plan, with a template that tofu works out, "
                                                + "so it cannot be taken out of the plan");
            }
            return null;
        }
        String name = VARIABLE_PREFIX + digest(path);
        variables.put(name, literal);
        return "${var." + name + "}";
    }

    private static String digest(String path) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(path.getBytes(StandardCharsets.UTF_8)), 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
