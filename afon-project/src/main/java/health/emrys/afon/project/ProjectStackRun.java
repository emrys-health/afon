package health.emrys.afon.project;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;

/**
 * The last run of a project stack, {@code up}, {@code down} or {@code nightly}, which {@code manage-project-stack} records in
 * {@code <afon-home>/logs/<project-stack>.last-run} as it starts and as it ends.
 *
 * @param command what was run, eg {@code up lon --from tre}
 * @param started when it started, in the local time of the machine
 * @param ended   when it ended, or {@code null} if it has not: it is running, or was interrupted, see {@code pid}
 * @param status  its exit status, or {@code null} if it has not ended
 * @param message the errors and warnings that it gave, which say what to resume from after a stage failed, or {@code null} if none
 * @param pid     the process that ran it
 */
public record ProjectStackRun(@NonNull String command, @NonNull String started, @Nullable String ended, @Nullable Integer status,
                              @Nullable String message, long pid) {

    public static @NonNull Path file(Path afonHome, String projectStack) {
        return afonHome.resolve("logs").resolve(projectStack + ".last-run");
    }

    /**
     * @return the run that the file records, or empty if there is none, or it cannot be read
     */
    public static @NonNull Optional<ProjectStackRun> read(Path file) {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
            String status = properties.getProperty("status");
            return Optional.of(new ProjectStackRun(properties.getProperty("command", ""), properties.getProperty("started", ""),
                                                   properties.getProperty("ended"), status == null ? null : Integer.valueOf(status),
                                                   properties.getProperty("message"), Long.parseLong(properties.getProperty("pid", "0"))));
        } catch (IOException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public void write(Path file) throws IOException {
        Properties properties = new Properties();
        properties.setProperty("command", command);
        properties.setProperty("started", started);
        properties.setProperty("pid", Long.toString(pid));
        if (ended != null) {
            properties.setProperty("ended", ended);
        }
        if (status != null) {
            properties.setProperty("status", status.toString());
        }
        if (message != null) {
            properties.setProperty("message", message);
        }
        Files.createDirectories(file.getParent());
        try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            properties.store(writer, null);
        }
    }
}
