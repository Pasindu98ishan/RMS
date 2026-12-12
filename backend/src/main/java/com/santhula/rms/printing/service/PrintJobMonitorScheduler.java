package com.santhula.rms.printing.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every 10 s: fails print jobs the agent did not answer within 60 s (P1-BILL-05). Off in the integration tests. */
@Component
@ConditionalOnProperty(name = "rms.printing.monitor-enabled", havingValue = "true", matchIfMissing = true)
public class PrintJobMonitorScheduler {

    private final PrintQueueService queue;

    public PrintJobMonitorScheduler(PrintQueueService queue) {
        this.queue = queue;
    }

    @Scheduled(fixedDelay = 10000, initialDelay = 10000)
    public void check() {
        queue.failStuck();
    }
}
