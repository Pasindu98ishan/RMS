package com.santhula.rms.common.idempotency;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Deletes idempotency records older than 24 h (data-model.md, idempotency_record retention), once an hour. */
@Component
public class IdempotencyCleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyCleanupScheduler.class);

    private final IdempotencyService service;

    public IdempotencyCleanupScheduler(IdempotencyService service) {
        this.service = service;
    }

    @Scheduled(initialDelayString = "PT5M", fixedDelayString = "PT1H")
    void tick() {
        try {
            int deleted = service.deleteExpired();
            if (deleted > 0) {
                log.info("Deleted {} expired idempotency records", deleted);
            }
        } catch (RuntimeException e) {
            log.warn("Idempotency cleanup failed, will retry in an hour: {}", e.toString());
        }
    }
}
