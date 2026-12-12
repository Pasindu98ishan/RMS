package com.santhula.rms.kitchen.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Checks every 5 s for silent kitchen stations (P1-KDS-06). Off in the integration tests (rms.kitchen.monitor-enabled=false). */
@Component
@ConditionalOnProperty(name = "rms.kitchen.monitor-enabled", havingValue = "true", matchIfMissing = true)
public class StationMonitorScheduler {

    private final StationMonitorService monitor;

    public StationMonitorScheduler(StationMonitorService monitor) {
        this.monitor = monitor;
    }

    @Scheduled(fixedDelay = 5000, initialDelay = 5000)
    public void check() {
        monitor.checkOffline();
    }
}
