package health.emrys.afon.ops;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.FileAppender;
import health.emrys.afon.config.ConfigUtils;
import health.emrys.afon.project.ProjectStackRun;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * Runs an action on a stack, logging to the log of the stack, {@code <afon-home>/logs/<stack-id>.log}, as a project stack logs to its own, unless a log file is given with
 * {@code --logging-file} or {@code AFON_LOGGING_FILE}, and recording the run in {@code <cdktf-dir>/<stack-id>.last-run}, so that each env has its own, see
 * {@link ProjectStackRun}.  A log or a record that cannot be written does not stop the run.
 */
final class StackRunLog {

    private StackRunLog() {
    }

    /**
     * @param stackId the stack, or {@code <cloud>-all}
     * @param command what is run, eg {@code deploy aws-full}
     * @param logs    the logs dir
     * @param given   the log file of this run, see {@link ConfigUtils#loggingFile}
     */
    static void run(String stackId, String command, Path cdktfDir, Path logs, String given, Runnable action) {
        String name = given.equals(ConfigUtils.DEFAULT_LOG_FILE) ? stackId + ".log" : given;
        Path log = logs.resolve(name);
        Path record = cdktfDir.resolve(stackId + ".last-run");
        String started = now();
        PrintStream errors = System.err;
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        record(record, command, started, null, null);
        append(log, String.format("=== %s manage-stack %s, on %s", started, command, cdktfDir));
        String before = redirect(log);
        // what is said on the console of a failure belongs in the log too, and in the record
        System.setErr(new PrintStream(new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                write(new byte[]{(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException {
                errors.write(bytes, offset, length);
                said.write(bytes, offset, length);
                append(log, bytes, offset, length);
            }
        }, true));
        int status = 1;
        try {
            action.run();
            status = 0;
        } finally {
            System.setErr(errors);
            if (before != null) {
                redirect(Path.of(before));
            }
            append(log, String.format("=== %s ended with status %d", now(), status));
            String message = said.toString(StandardCharsets.UTF_8).strip();
            record(record, command, started, status, message.isEmpty() ? null : message);
        }
    }

    /**
     * @return the file that the logging wrote to before, or {@code null} if it does not log to a file
     */
    private static String redirect(Path file) {
        if (LoggerFactory.getILoggerFactory() instanceof LoggerContext context) {
            Appender<?> appender = context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("FILE_CORE");
            if (appender instanceof FileAppender<?> fileAppender) {
                String before = fileAppender.getFile();
                fileAppender.stop();
                fileAppender.setFile(file.toString());
                fileAppender.start();
                return before;
            }
        }
        return null;
    }

    private static void record(Path file, String command, String started, Integer status, String message) {
        try {
            new ProjectStackRun(command, started, status == null ? null : now(), status, message, ProcessHandle.current().pid()).write(file);
        } catch (IOException e) {
            System.err.printf("Cannot record the run in %s: %s%n", file, e.getMessage());
        }
    }

    private static void append(Path log, String line) {
        byte[] bytes = (line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
        try {
            append(log, bytes, 0, bytes.length);
        } catch (UncheckedIOException e) {
            System.err.printf("Cannot write the log %s: %s%n", log, e.getMessage());
        }
    }

    private static void append(Path log, byte[] bytes, int offset, int length) {
        try {
            Files.createDirectories(log.getParent());
            try (OutputStream out = Files.newOutputStream(log, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                out.write(bytes, offset, length);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String now() {
        return LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }
}
