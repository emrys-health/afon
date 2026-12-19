package health.emrys.afon.portal;

import health.emrys.afon.project.FileProjectStackProvider;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Reads the tail of the log of a project stack, {@code <home>/logs/<project-stack>.log}, which {@code manage-project-stack} writes,
 * or of a stack, {@code <home>/logs/<stack-id>.log}, which {@code manage-stack} writes.
 */
@Component
class Logs {

    /** How much of the tail of a log is read, as a log grows to hundreds of MB. */
    static final int TAIL = 100_000;

    /**
     * @param path      the log file
     * @param exists    whether there is one: no run of the project stack has written one yet if not
     * @param truncated whether the text is only the end of the log
     * @param text      the text, with the ANSI codes of its colours, as in the file, for the viewer to show
     */
    record Log(String path, boolean exists, boolean truncated, String text) {
    }

    private final Path home;

    Logs(PortalSettings settings) {
        this.home = settings.home();
    }

    /**
     * @return the log of the project stack with the id, or empty if it has no file
     * @throws IllegalArgumentException if the id is not a project stack id, which also keeps it from naming a path
     */
    Optional<Log> of(String id) {
        if (!Files.isRegularFile(FileProjectStackProvider.projectFile(home, id))) {
            return Optional.empty();
        }
        return Optional.of(tail(home.resolve("logs").resolve(id + ".log")));
    }

    /**
     * @return the log of the stack with the id, which the envs share
     * @throws IllegalArgumentException if it is not a stack id, which keeps it from naming a path
     */
    Log ofStack(String id) {
        if (!id.matches(Stacks.ID)) {
            throw new IllegalArgumentException("Not a stack id: " + id);
        }
        return tail(home.resolve("logs").resolve(id + ".log"));
    }

    private static Log tail(Path file) {
        if (!Files.isRegularFile(file)) {
            return new Log(file.toString(), false, false, "");
        }
        try (SeekableByteChannel channel = Files.newByteChannel(file)) {
            long size = channel.size();
            boolean truncated = size > TAIL;
            ByteBuffer bytes = ByteBuffer.allocate((int) Math.min(size, TAIL));
            channel.position(size - bytes.capacity());
            while (bytes.hasRemaining() && channel.read(bytes) >= 0) {
                // until the end is read
            }
            String text = new String(bytes.array(), 0, bytes.position(), StandardCharsets.UTF_8);
            if (truncated) {
                // which starts within a line
                text = text.substring(text.indexOf('\n') + 1);
            }
            return new Log(file.toString(), true, truncated, text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
