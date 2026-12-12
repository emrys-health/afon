package health.emrys.afon.ops.tofu;

import health.emrys.afon.ops.scripts.ProcessLogLevels;
import health.emrys.afon.ops.steps.DurationUtils;
import health.emrys.afon.ops.synth.PlanGuards;
import org.slf4j.Logger;
import sun.misc.Signal;
import sun.misc.SignalHandler;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;

import static org.slf4j.LoggerFactory.getLogger;

/**
 * Stops tofu gracefully when the run is interrupted, eg by Ctrl-C, so that it saves what it has created to its state, and stops the
 * whole run: once the run is stopping, nothing more is run, not even a retry.
 * <p>
 * Tofu must be interrupted only once: a second signal makes it quit at once, losing from its state what it created since it last
 * saved it.  Ctrl-C in a terminal reaches tofu as well as the JVM, which share a process group, so on SIGINT the JVM only waits.
 * Otherwise, eg on a {@code kill} of the JVM, tofu has not been told to stop, so the JVM sends it a SIGINT.
 */
public class TofuStopper {

    private static final String STOPPED = "Tofu has exited, and the run is stopped: no further steps will run.";

    private static final Logger logger = getLogger(TofuStopper.class);

    private static final TofuStopper INSTANCE = new TofuStopper();

    private volatile boolean stopping;
    /** Whether the JVM was sent SIGINT, as tofu then was too */
    private volatile boolean interrupted;
    private Duration timeout;
    /** What follows the apply that tofu runs, or {@code null} if what it runs creates nothing */
    private TofuTracker applying;

    public static TofuStopper instance() {
        return INSTANCE;
    }

    /**
     * Gets ready to run tofu, which is started by {@code start}, unless the run is stopping, in which case this does not return.
     *
     * @param timeout how long tofu is given to exit once interrupted, before it is killed
     * @param applying what follows the apply that tofu is to run, or {@code null} if what it is to run creates nothing
     */
    public void start(Duration timeout, TofuTracker applying, Start start) throws IOException {
        synchronized (this) {
            if (!stopping) {
                if (this.timeout == null) {
                    noteInterrupts();
                    Runtime.getRuntime().addShutdownHook(new Thread(this::stopTofu, "tofu-stopper"));
                }
                this.timeout = timeout;
                this.applying = applying;
                start.start();
                return;
            }
        }
        parkIfStopping();
    }

    @FunctionalInterface
    public interface Start {
        void start() throws IOException;
    }

    /**
     * Does not return if the run is stopping, so that the caller neither retries nor carries on to what follows, eg deleting the
     * state: the JVM exits once tofu has.
     */
    public void parkIfStopping() {
        while (stopping) {
            LockSupport.park(this);
        }
    }

    /** Exits on SIGINT as the JVM does by default, but noting that it was one. */
    private void noteInterrupts() {
        try {
            SignalHandler previous = Signal.handle(new Signal("INT"), signal -> {
                interrupted = true;
                System.exit(128 + signal.getNumber());
            });
            if (previous == SignalHandler.SIG_IGN) {
                // eg run in the background: carry on ignoring it
                Signal.handle(new Signal("INT"), previous);
            }
        } catch (IllegalArgumentException e) {
            logger.warn("Cannot handle SIGINT, so interrupting the run may lose resources from the tofu state", e);
        }
    }

    private void stopTofu() {
        Duration allowed;
        TofuTracker apply;
        synchronized (this) {
            stopping = true;
            allowed = timeout;
            apply = applying;
        }
        List<ProcessHandle> running = ProcessHandle.current().children().filter(TofuStopper::isTofu).toList();
        running.forEach(tofu -> stop(tofu, allowed, !interrupted));
        List<String> unrecorded = apply == null ? List.of() : apply.unrecorded();
        if (!running.isEmpty() || !unrecorded.isEmpty()) {
            report(apply == null ? STOPPED : stoppedMessage(apply.stackId(), apply.clusterState(), !unrecorded.isEmpty()));
        }
        if (!unrecorded.isEmpty()) {
            report(unrecordedWarning(apply.stackId(), unrecorded));
        }
    }

    /** @return the message that an interrupted apply has stopped, with what became of the cluster and what to do next */
    static String stoppedMessage(String stackId, String clusterState, boolean unrecorded) {
        return String.format("""
            %s
            %s
            The stack must be deleted%s, with: afon-cli.sh manage-stack delete %s""",
            STOPPED, clusterState, unrecorded ? ", after what is named below" : "", stackId);
    }

    /** @return the warning naming the resources that the cloud may have, but the tofu state does not */
    static String unrecordedWarning(String stackId, List<String> resources) {
        return String.format("""
            These resources were being created when tofu stopped, and are not in the tofu state, so the cloud may have them with nothing \
            to destroy them:
            %s
            Once they are created, delete them in the cloud, with the command given for each, then delete the stack with: afon-cli.sh manage-stack delete %s
            or delete all that the stack has in the cloud with: %s --force""",
            "- " + String.join("\n- ", resources), stackId, PlanGuards.cleanupCommand(stackId));
    }

    private static boolean isTofu(ProcessHandle process) {
        return process.info().command().map(command -> new File(command).getName().equals("tofu")).orElse(false);
    }

    /**
     * Waits for the process to exit, killing it if it has not within the time allowed.
     *
     * @param interrupt whether to send it SIGINT first, ie if it has not had one
     */
    static void stop(ProcessHandle process, Duration timeout, boolean interrupt) {
        String allowed = DurationUtils.formatDuration(timeout.toMillis());
        report("Stopping: waiting up to " + allowed + " for tofu to save its state.");
        try {
            if (interrupt) {
                new ProcessBuilder("kill", "-INT", Long.toString(process.pid())).inheritIO().start().waitFor();
            }
            process.onExit().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            report("Tofu did not exit within " + allowed + " and is killed: its state may be missing resources.");
            process.destroyForcibly();
        } catch (IOException | ExecutionException e) {
            report("Could not interrupt tofu, so it is killed, and its state may be missing resources: " + e.getMessage());
            process.destroyForcibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    /** Logs the message, so that it is kept, and writes it to the console, if the logger does not show it there. */
    private static void report(String message) {
        logger.warn(message);
        if (!ProcessLogLevels.consoleLogsOutput()) {
            System.err.println(message);
        }
    }
}
