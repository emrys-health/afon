package health.emrys.afon.portal;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Whether a stack is deployed, as the tofu state that this machine has of it records, see {@code ConfigUtils.tfStatePath}.  The cloud is not asked: a
 * delete removes the state once nothing is left, so a state that records resources is a stack that is deployed, or was not deleted in full.
 */
enum StackStatus {
    /** The state records resources. */
    UP,
    /** There is no state, or it records no resource. */
    DOWN,
    /** A resource is marked as tainted, eg as its creation did not finish. */
    INCOMPLETE,
    /** Tofu holds the lock of the state: a deploy or a delete is running, or one was killed and left it. */
    IN_PROGRESS,
    /** The state cannot be read. */
    UNKNOWN;

    static StackStatus of(Path cdktfDir, String stack) {
        String state = "terraform." + stack + ".tfstate";
        if (Files.exists(cdktfDir.resolve("." + state + ".lock.info"))) {
            return IN_PROGRESS;
        }
        Path file = cdktfDir.resolve(state);
        if (!Files.exists(file)) {
            return DOWN;
        }
        try {
            String content = Files.readString(file);
            if (content.isBlank()) {
                return DOWN;
            }
            boolean deployed = false;
            for (JsonNode resource : JsonMapper.shared().readTree(content).path("resources")) {
                // data sources are not resources of the cloud, and an entry without instances is deployed nowhere
                if (!"managed".equals(resource.path("mode").asString("managed")) || resource.path("instances").isEmpty()) {
                    continue;
                }
                deployed = true;
                for (JsonNode instance : resource.path("instances")) {
                    if ("tainted".equals(instance.path("status").asString(""))) {
                        return INCOMPLETE;
                    }
                }
            }
            return deployed ? UP : DOWN;
        } catch (IOException | JacksonException e) {
            return UNKNOWN;
        }
    }

    /**
     * @return the status of a project stack from those of its stacks: theirs if they agree, else the one that most needs attention, else partly up
     */
    static String of(List<StackStatus> stacks) {
        for (StackStatus status : List.of(IN_PROGRESS, UNKNOWN, INCOMPLETE)) {
            if (stacks.contains(status)) {
                return status.label();
            }
        }
        if (stacks.contains(UP)) {
            return stacks.contains(DOWN) ? "partly up" : UP.label();
        }
        return DOWN.label();
    }

    String label() {
        return name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    /**
     * @return the status with the label
     */
    static StackStatus labelled(String label) {
        return valueOf(label.toUpperCase(Locale.ROOT).replace(' ', '_'));
    }
}
