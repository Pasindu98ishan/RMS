package com.santhula.rms.testsupport;

import com.santhula.rms.auth.service.BootstrapOwner;
import com.santhula.rms.auth.service.RegistrationRateLimiter;
import com.santhula.rms.kitchen.service.StationMonitorService;
import com.santhula.rms.printing.service.PrintQueueService;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * QA helpers, ONLY under the `test` Spring profile (lead decision on QA Q26). Not part of the
 * public contract. Served at /api/v1/test/... and open without a token; in any other profile the
 * class is not loaded and these paths return 404 (TestSupportAbsentIT).
 */
@RestController
@Profile("test")
@RequestMapping("/test")
public class TestSupportController {

    private final MutableClock clock;
    private final DatabaseReset databaseReset;
    private final BootstrapOwner bootstrapOwner;
    private final RegistrationRateLimiter rateLimiter;
    private final StationMonitorService stationMonitor;
    private final PrintQueueService printQueue;

    public TestSupportController(MutableClock clock, DatabaseReset databaseReset, BootstrapOwner bootstrapOwner,
                                 RegistrationRateLimiter rateLimiter, StationMonitorService stationMonitor, PrintQueueService printQueue) {
        this.stationMonitor = stationMonitor;
        this.printQueue = printQueue;
        this.clock = clock;
        this.databaseReset = databaseReset;
        this.bootstrapOwner = bootstrapOwner;
        this.rateLimiter = rateLimiter;
    }

    /** Either field or both (they add up); a missing one counts as 0. */
    public record AdvanceClockRequest(Long minutes, Long seconds) {
    }

    /**
     * Moves the server clock forward: {"minutes": 16} to pass the 15-minute account lock, {"seconds": 31} for the 30 s
     * kitchen offline rule, the 10 s undo window or the 60 s stuck print job (M1.3), or both.
     */
    @PostMapping("/clock/advance")
    public ResponseEntity<Map<String, Object>> advance(@RequestBody AdvanceClockRequest req) {
        long minutes = req.minutes() == null ? 0 : req.minutes();
        long seconds = req.seconds() == null ? 0 : req.seconds();
        if (minutes < 0 || seconds < 0) {
            return ResponseEntity.badRequest().body(Map.of("detail", "minutes and seconds must be >= 0"));
        }
        clock.advance(Duration.ofMinutes(minutes).plusSeconds(seconds));
        return ResponseEntity.ok(now());
    }

    /**
     * Runs the time-based checks now instead of waiting for their schedulers (5 s / 10 s): the kitchen station offline
     * check and the stuck print job check. Returns how many stations went offline and how many jobs failed.
     */
    @PostMapping("/monitors/run")
    public ResponseEntity<Map<String, Object>> runMonitors() {
        return ResponseEntity.ok(Map.of("stationsOffline", stationMonitor.checkOffline(), "printJobsFailed", printQueue.failStuck()));
    }

    /** Back to real time. */
    @PostMapping("/clock/reset")
    public ResponseEntity<Map<String, Object>> resetClock() {
        clock.reset();
        return ResponseEntity.ok(now());
    }

    /**
     * Empties every table (audit log included), re-runs the seed (branch, permissions, roles,
     * settings), re-creates the bootstrap owner, clears rate limits and resets the clock.
     * Registered terminals are gone afterwards: register again.
     */
    @PostMapping("/reset")
    public ResponseEntity<Void> reset() {
        databaseReset.truncateAndSeed();
        rateLimiter.clear();
        clock.reset();
        bootstrapOwner.run(null);
        return ResponseEntity.noContent().build();
    }

    private Map<String, Object> now() {
        Instant now = clock.instant();
        return Map.of("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC).toString(), "offsetMinutes", clock.offset().toMinutes(),
                "offsetSeconds", clock.offset().toSeconds());
    }
}
