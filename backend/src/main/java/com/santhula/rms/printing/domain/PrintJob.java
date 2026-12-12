package com.santhula.rms.printing.domain;

import com.santhula.rms.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One print job for one POS terminal's print agent (P1-BILL-05, ADR-003, ADR-009). The payload is the receipt document
 * the agent renders to ESC/POS. QUEUED -> SENT -> PRINTED | FAILED; a FAILED job can be retried (QUEUED again).
 */
@Entity
@Table(name = "print_job")
public class PrintJob extends BaseEntity {

    @Column(name = "branch_id", nullable = false)
    private UUID branchId;
    @Column(name = "terminal_id", nullable = false)
    private UUID terminalId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PrintJobType type;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PrintJobStatus status = PrintJobStatus.QUEUED;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private Map<String, Object> payload;
    @Column(nullable = false)
    private int attempts;
    private String error;
    @Column(name = "sent_at")
    private Instant sentAt;
    @Column(name = "printed_at")
    private Instant printedAt;

    protected PrintJob() {
    }

    public PrintJob(UUID branchId, UUID terminalId, PrintJobType type, Map<String, Object> payload) {
        this.branchId = branchId;
        this.terminalId = terminalId;
        this.type = type;
        this.payload = payload;
    }

    /** Pushed to the connected agent. */
    public void markSent(Instant at) {
        status = PrintJobStatus.SENT;
        sentAt = at;
        attempts++;
    }

    public void markPrinted(Instant at) {
        status = PrintJobStatus.PRINTED;
        printedAt = at;
        error = null;
    }

    public void markFailed(String reason) {
        status = PrintJobStatus.FAILED;
        error = reason == null ? null : reason.length() > 500 ? reason.substring(0, 500) : reason;
    }

    /** Retry: back in the queue (the attempt counter is kept). */
    public void requeue() {
        status = PrintJobStatus.QUEUED;
        error = null;
        sentAt = null;
    }

    public UUID getBranchId() {
        return branchId;
    }

    public UUID getTerminalId() {
        return terminalId;
    }

    public PrintJobType getType() {
        return type;
    }

    public PrintJobStatus getStatus() {
        return status;
    }

    public Map<String, Object> getPayload() {
        return payload;
    }

    public int getAttempts() {
        return attempts;
    }

    public String getError() {
        return error;
    }

    public Instant getSentAt() {
        return sentAt;
    }

    public Instant getPrintedAt() {
        return printedAt;
    }
}
