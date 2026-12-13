package health.emrys.afon.ops.project;

import health.emrys.afon.config.ConfigUtils;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;

/**
 * The log of a project stack, {@code <afon-home>/logs/<project-stack>.log}: what the commands of a run of the project stack log, and what the run says of
 * its stages, so that the runs of different project stacks, which may be at the same time, are not mixed in one file.  A log file that the deployer names,
 * with {@code --logging-file} or {@code AFON_LOGGING_FILE}, is used instead.
 */
final class ProjectStackLog implements AutoCloseable {

    private final OutputStream file;

    private ProjectStackLog(OutputStream file) {
        this.file = file;
    }

    /**
     * @param given the log file of this run, see {@link ConfigUtils#loggingFile}
     * @return the name of the log file of a run of the project stack
     */
    static String name(String projectStack, String given) {
        return given.equals(ConfigUtils.DEFAULT_LOG_FILE) ? projectStack + ".log" : given;
    }

    /**
     * @return the env that makes a command of Afon log to the file
     */
    static Map<String, String> env(String name) {
        return Map.of(ConfigUtils.AFON_LOGGING_FILE_ENV, name);
    }

    /**
     * Opens the log, to add to it, as the commands that log to it also do.
     */
    static ProjectStackLog open(Path afonHome, String name) throws IOException {
        Path logs = Files.createDirectories(afonHome.resolve("logs"));
        return new ProjectStackLog(Files.newOutputStream(logs.resolve(name), StandardOpenOption.CREATE, StandardOpenOption.APPEND));
    }

    /**
     * @return a stream that writes to the console, to the log and to any other given
     */
    PrintStream tee(PrintStream console, OutputStream... others) {
        return new PrintStream(new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                write(new byte[]{(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException {
                console.write(bytes, offset, length);
                file.write(bytes, offset, length);
                for (OutputStream other : others) {
                    other.write(bytes, offset, length);
                }
            }

            @Override
            public void flush() {
                console.flush();
            }
        }, true);
    }

    void println(String line) {
        try {
            file.write((line + System.lineSeparator()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() throws IOException {
        file.close();
    }
}
