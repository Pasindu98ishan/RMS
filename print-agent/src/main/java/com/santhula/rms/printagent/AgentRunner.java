package com.santhula.rms.printagent;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Keeps the agent connected: connect, catch up on waiting jobs over REST, print what arrives, and after any drop
 * reconnect with a growing delay (1 s, 2 s, 4 s ... up to the configured maximum, back to 1 s after a good connection).
 * Jobs are printed on one worker thread, in arrival order.
 */
public final class AgentRunner {

    private static final Logger log = Logger.getLogger(AgentRunner.class.getName());

    /** How the runner waits between attempts (a test passes one that does not sleep). */
    public interface Sleeper {
        void sleep(Duration d) throws InterruptedException;
    }

    private final JobStream stream;
    private final ServerApi server;
    private final JobProcessor processor;
    private final Duration maxDelay;
    private final Sleeper sleeper;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "print-worker");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean running = new AtomicBoolean(true);

    public AgentRunner(JobStream stream, ServerApi server, JobProcessor processor, Duration maxDelay, Sleeper sleeper) {
        this.stream = stream;
        this.server = server;
        this.processor = processor;
        this.maxDelay = maxDelay;
        this.sleeper = sleeper;
    }

    /** Runs until {@link #stop()} (or {@code maxConnections} connection attempts, for tests; 0 = no limit). */
    public void run(int maxConnections) {
        int failures = 0;
        int connections = 0;
        while (running.get() && (maxConnections == 0 || connections < maxConnections)) {
            connections++;
            AtomicBoolean connected = new AtomicBoolean(false);
            try {
                stream.run(this::submit, () -> {
                    connected.set(true);
                    catchUp();
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.log(Level.WARNING, "Connection lost: " + e.getMessage());
            }
            failures = connected.get() ? 0 : failures + 1;
            if (!running.get()) {
                break;
            }
            Duration delay = delay(failures);
            log.info("Reconnecting in " + delay.toSeconds() + " s");
            try {
                sleeper.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    public void stop() {
        running.set(false);
    }

    /** 1 s after a good connection, then doubling per failed attempt, at most {@code maxDelay}. */
    Duration delay(int failures) {
        long seconds = 1L << Math.min(failures, 10);
        return Duration.ofSeconds(Math.min(seconds, Math.max(1, maxDelay.toSeconds())));
    }

    /** Everything queued or sent while the agent was away (the processor skips ids it already printed). */
    private void catchUp() {
        worker.submit(() -> {
            try {
                for (JsonNode job : server.waitingJobs()) {
                    processor.handle(job);
                }
            } catch (Exception e) {
                log.log(Level.WARNING, "Could not load the waiting jobs: " + e.getMessage());
            }
        });
    }

    private void submit(JsonNode job) {
        worker.submit(() -> processor.handle(job));
    }

    /** Waits until the jobs submitted so far are printed (tests). */
    void drain() throws Exception {
        worker.submit(() -> { }).get();
    }
}
