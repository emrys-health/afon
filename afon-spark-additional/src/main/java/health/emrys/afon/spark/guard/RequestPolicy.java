package health.emrys.afon.spark.guard;

import org.apache.spark.connect.proto.AddArtifactsRequest;
import org.apache.spark.connect.proto.ExecuteExternalCommand;
import org.apache.spark.connect.proto.JavaUDF;
import org.apache.spark.connect.proto.Read;
import org.apache.spark.connect.proto.ScalarScalaUDF;
import org.apache.spark.connect.proto.StreamingQueryManagerCommand;
import org.apache.spark.connect.proto.WriteOperation;
import org.apache.spark.connect.proto.WriteOperationV2;
import org.apache.spark.connect.proto.WriteStreamOperationStart;
import org.sparkproject.connect.protobuf.Descriptors.FieldDescriptor;
import org.sparkproject.connect.protobuf.Message;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.StreamSupport;

/**
 * What the Spark Connect server refuses of a request, before Spark reads it, and the user that a request is made as.
 *
 * <p>The users of the one server share its driver and its executors, so the code that one of them runs there can reach what
 * the others have: their sessions' settings, their tokens among them, in the driver, and their data and credentials in the
 * executors' memory.  Python runs in processes of its own, away from the JVM, but JVM code runs in it, so none is taken:
 * <ul>
 *   <li>no Scala or Java UDF, whose payload is a Java-serialised object, which the driver deserialises, which alone can run code,
 *       as it reads the plan;</li>
 *   <li>no listener of streaming queries written in Scala or Java, which is a Java-serialised object too;</li>
 *   <li>no external command, which runs a class that the client names;</li>
 *   <li>no artifact but those that hold no JVM code: the cached local relations, that a client sends of a large DataFrame, and
 *       Python files, archives and files.  Jars and classes, and anything else, are refused.</li>
 * </ul>
 * Nor does it read or write files anywhere but in the clouds' object stores, see {@link Locations}: not the disks of the server,
 * which every user shares.  The paths of a read are checked here, before Spark lists and samples the files, as it does to find
 * their schema, so that nothing of a local file is read at all; and those of a stream's sink and its checkpoint, which no plan
 * that {@link PlanPolicy} sees holds.
 * What Spark makes of a plan, once it has read it, eg {@code ADD JAR} in SQL, is refused by {@link PlanPolicy}.
 */
final class RequestPolicy {

    /** The artifacts that hold no JVM code, by the prefix of their names. */
    static final List<String> ALLOWED_ARTIFACTS = List.of("cache/", "pyfiles/", "archives/", "files/");

    /** The first path element of an allowed artifact name, matched after normalisation. */
    private static final Set<String> ALLOWED_ARTIFACT_ROOTS = Set.of("cache", "pyfiles", "archives", "files");

    static final String NO_JVM_CODE = "the Spark Connect server runs no JVM code of its clients: use Python UDFs instead of Scala or Java ones";

    private RequestPolicy() {
    }

    /**
     * @return why the request is refused, or nothing if it is not
     */
    static Optional<String> refusal(Message request) {
        if (request instanceof AddArtifactsRequest artifacts) {
            for (String name : artifactNames(artifacts)) {
                if (!isAllowedArtifactName(name)) {
                    return Optional.of("the artifact '" + name + "' is refused, as " + NO_JVM_CODE);
                }
            }
            return Optional.empty();
        }
        Deque<Message> pending = new ArrayDeque<>(List.of(request));
        while (!pending.isEmpty()) {
            Message message = pending.pop();
            Optional<String> refused = refusalOf(message);
            if (refused.isPresent()) {
                return refused;
            }
            for (Map.Entry<FieldDescriptor, Object> field : message.getAllFields().entrySet()) {
                if (field.getKey().getJavaType() != FieldDescriptor.JavaType.MESSAGE) {
                    continue;
                }
                if (field.getKey().isRepeated()) {
                    for (Object element : (List<?>) field.getValue()) {
                        pending.push((Message) element);
                    }
                } else {
                    pending.push((Message) field.getValue());
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<String> refusalOf(Message message) {
        if (message instanceof ScalarScalaUDF || message instanceof JavaUDF) {
            return Optional.of(NO_JVM_CODE);
        }
        if (message instanceof StreamingQueryManagerCommand.StreamingQueryListenerCommand listener && !listener.getListenerPayload().isEmpty()) {
            return Optional.of("a listener of streaming queries written in Scala or Java is refused, as " + NO_JVM_CODE);
        }
        if (message instanceof ExecuteExternalCommand) {
            return Optional.of("external commands are refused, as " + NO_JVM_CODE);
        }
        if (message instanceof Read.DataSource source) {
            return firstOf(locationRefusal(source.getPathsList()), optionsRefusal(source.getOptionsMap()));
        }
        if (message instanceof WriteOperation write) {
            return firstOf(write.hasPath() ? Locations.refusal(write.getPath()) : Optional.empty(), optionsRefusal(write.getOptionsMap()));
        }
        if (message instanceof WriteOperationV2 write) {
            return optionsRefusal(write.getOptionsMap());
        }
        if (message instanceof WriteStreamOperationStart stream) {
            return firstOf(stream.hasPath() ? Locations.refusal(stream.getPath()) : Optional.empty(), optionsRefusal(stream.getOptionsMap()));
        }
        return Optional.empty();
    }

    private static Optional<String> locationRefusal(List<String> locations) {
        return locations.stream().map(Locations::refusal).flatMap(Optional::stream).findFirst();
    }

    private static Optional<String> optionsRefusal(Map<String, String> options) {
        return options.entrySet().stream().map(o -> Locations.optionRefusal(o.getKey(), o.getValue())).flatMap(Optional::stream).findFirst();
    }

    @SafeVarargs
    private static Optional<String> firstOf(Optional<String>... refusals) {
        for (Optional<String> refusal : refusals) {
            if (refusal.isPresent()) {
                return refusal;
            }
        }
        return Optional.empty();
    }

    /**
     * Whether an artifact name is a plain relative path under one of the allowed roots, with no traversal, no fragment
     * other than a single safe element for archives, and whose normalised form matches the submitted form, so that the
     * guard and Spark's {@code ArtifactManager} agree on which directory the artifact lands in.
     */
    private static boolean isAllowedArtifactName(String name) {
        if (name == null || name.isEmpty() || name.contains("\\")) {
            return false;
        }
        // A '#' fragment is only supported, and only as a single safe path element, for archives.
        String pathPart = name;
        String fragment = null;
        int hash = name.indexOf('#');
        if (hash >= 0) {
            pathPart = name.substring(0, hash);
            fragment = name.substring(hash + 1);
            if (name.indexOf('#', hash + 1) >= 0) {
                return false;
            }
        }
        Path path;
        try {
            path = Paths.get(pathPart);
        } catch (InvalidPathException e) {
            return false;
        }
        if (path.isAbsolute() || pathPart.startsWith("/")) {
            return false;
        }
        if (StreamSupport.stream(path.spliterator(), false)
                         .map(Path::toString)
                         .anyMatch(e -> e.equals("..") || e.equals(".") || e.isEmpty())) {
            return false;
        }
        if (!path.normalize().toString().equals(pathPart)) {
            return false;
        }
        if (path.getNameCount() < 2) {
            // Must be a plain relative name under an allowed root, i.e. '<root>/<element>...'.
            return false;
        }
        String root = path.getName(0).toString();
        if (!ALLOWED_ARTIFACT_ROOTS.contains(root)) {
            return false;
        }
        if (fragment != null) {
            if (!root.equals("archives")) {
                return false;
            }
            if (fragment.isEmpty() || fragment.contains("/") || fragment.contains("\\")
                || fragment.equals(".") || fragment.equals("..")) {
                return false;
            }
            Path fragmentPath;
            try {
                fragmentPath = Paths.get(fragment);
            } catch (InvalidPathException e) {
                return false;
            }
            if (fragmentPath.isAbsolute() || fragmentPath.getNameCount() != 1
                || !fragmentPath.getName(0).toString().equals(fragment)) {
                return false;
            }
        }
        return true;
    }

    /** The names of the artifacts of the request; a chunk after the first names none, as it is of the artifact that the first began. */
    private static List<String> artifactNames(AddArtifactsRequest request) {
        List<String> names = new ArrayList<>();
        if (request.hasBatch()) {
            request.getBatch().getArtifactsList().forEach(artifact -> names.add(artifact.getName()));
        }
        if (request.hasBeginChunk()) {
            names.add(request.getBeginChunk().getName());
        }
        return names;
    }

    /**
     * @return the request, made as the given user, whoever the client said it was: the server keys a session by its user and its id,
     * so that no client can reach a session of another user's, even if it knows its id
     */
    @SuppressWarnings("unchecked")
    static <T extends Message> T asUser(T request, String userId) {
        FieldDescriptor contextField = request.getDescriptorForType().findFieldByName("user_context");
        if (contextField == null || contextField.getJavaType() != FieldDescriptor.JavaType.MESSAGE) {
            return request;
        }
        Message         context     = (Message) request.getField(contextField);
        FieldDescriptor userIdField = context.getDescriptorForType().findFieldByName("user_id");
        Message         asUser      = context.toBuilder().setField(userIdField, userId).build();
        return (T) request.toBuilder().setField(contextField, asUser).build();
    }
}
