package com.santhula.rms.printing.domain;

/** Print job status (P1-BILL-05): QUEUED, SENT (pushed to the connected agent), PRINTED or FAILED (can be retried). */
public enum PrintJobStatus {
    QUEUED,
    SENT,
    PRINTED,
    FAILED
}
