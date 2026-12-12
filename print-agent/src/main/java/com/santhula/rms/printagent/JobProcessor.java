package com.santhula.rms.printagent;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Prints one job: skips (and re-acknowledges) an id it already printed, renders the document, tries the printer up to
 * {@code maxAttempts} times, remembers the id, and reports PRINTED or FAILED with the printer's error (P1-BILL-05,
 * scope decisions 8 and 10). Thread-safe: jobs are handled one at a time.
 */
public final class JobProcessor {

    private static final Logger log = Logger.getLogger(JobProcessor.class.getName());

    private final EscPosRenderer renderer;
    private final PrinterSink printer;
    private final PrintedJobs printed;
    private final ServerApi server;
    private final int maxAttempts;
    private final long retryDelayMillis;

    public JobProcessor(EscPosRenderer renderer, PrinterSink printer, PrintedJobs printed, ServerApi server, int maxAttempts, long retryDelayMillis) {
        this.renderer = renderer;
        this.printer = printer;
        this.printed = printed;
        this.server = server;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.retryDelayMillis = retryDelayMillis;
    }

    /** @return true when the job was printed now (false: skipped as a duplicate, or failed) */
    public synchronized boolean handle(JsonNode job) {
        String id = job.path("id").asText();
        if (id.isEmpty()) {
            return false;
        }
        if (printed.contains(id)) {
            log.info("Job " + id + " was already printed; not printing it again");
            ackQuietly(id, true, null);
            return false;
        }
        byte[] bytes = renderer.render(job.path("document"));
        String lastError = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                printer.print(bytes);
                printed.add(id);
                ackQuietly(id, true, null);
                log.info("Job " + id + " printed");
                return true;
            } catch (IOException e) {
                lastError = e.getMessage();
                log.log(Level.WARNING, "Job " + id + " attempt " + attempt + " of " + maxAttempts + " failed: " + lastError);
                sleep();
            }
        }
        ackQuietly(id, false, lastError);
        return false;
    }

    private void ackQuietly(String id, boolean ok, String error) {
        try {
            server.ack(id, ok, error);
        } catch (IOException e) {
            // The server re-sends unanswered jobs and fails them after 60 s; the printed id stops a second print.
            log.log(Level.WARNING, "Could not report job " + id + ": " + e.getMessage());
        }
    }

    private void sleep() {
        if (retryDelayMillis <= 0) {
            return;
        }
        try {
            Thread.sleep(retryDelayMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
