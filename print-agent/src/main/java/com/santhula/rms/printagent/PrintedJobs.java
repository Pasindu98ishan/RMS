package com.santhula.rms.printagent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The ids of the last jobs this agent printed, kept on disk (one per line), so a reconnect, a re-sent job or a restart
 * never prints the same receipt twice (P1-BILL-05, scope decision 8). Bounded: the oldest ids drop off.
 */
public final class PrintedJobs {

    public static final int KEEP = 500;

    private final Path file;
    private final Deque<String> order = new ArrayDeque<>();
    private final Set<String> ids = new HashSet<>();

    public PrintedJobs(Path file) {
        this.file = file;
        if (Files.exists(file)) {
            try {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    if (!line.isBlank()) {
                        remember(line.trim());
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot read " + file, e);
            }
        }
    }

    public synchronized boolean contains(String jobId) {
        return ids.contains(jobId);
    }

    /** Records a printed job and writes the list to disk (written to a temp file, then moved, so a crash cannot corrupt it). */
    public synchronized void add(String jobId) throws IOException {
        if (ids.contains(jobId)) {
            return;
        }
        remember(jobId);
        if (file.toAbsolutePath().getParent() != null) {
            Files.createDirectories(file.toAbsolutePath().getParent());
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(tmp, List.copyOf(order), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    public synchronized int size() {
        return ids.size();
    }

    private void remember(String id) {
        if (ids.add(id)) {
            order.addLast(id);
            while (order.size() > KEEP) {
                ids.remove(order.removeFirst());
            }
        }
    }
}
