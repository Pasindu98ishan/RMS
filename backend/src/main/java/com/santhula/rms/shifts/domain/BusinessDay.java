package com.santhula.rms.shifts.domain;

import com.santhula.rms.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One trading day of the branch (data-model.md, Shifts). Opened by the first order after the day start time
 * (m1.2-scope.md §3.2); order and KOT numbers restart on each one. Day-end with the Z report is M1.5.
 */
@Entity
@Table(name = "business_day")
public class BusinessDay extends BaseEntity {

    @Column(name = "branch_id", nullable = false)
    private UUID branchId;
    @Column(name = "business_date", nullable = false)
    private LocalDate businessDate;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private BusinessDayStatus status;
    @Column(name = "opened_at", nullable = false)
    private Instant openedAt;
    @Column(name = "closed_at")
    private Instant closedAt;
    @Column(name = "closed_by")
    private UUID closedBy;

    protected BusinessDay() {
    }

    public BusinessDay(UUID branchId, LocalDate businessDate, Instant openedAt) {
        this.branchId = branchId;
        this.businessDate = businessDate;
        this.status = BusinessDayStatus.OPEN;
        this.openedAt = openedAt;
    }

    public LocalDate getBusinessDate() {
        return businessDate;
    }

    public BusinessDayStatus getStatus() {
        return status;
    }

    public Instant getOpenedAt() {
        return openedAt;
    }

    public Instant getClosedAt() {
        return closedAt;
    }

    public boolean isOpen() {
        return status == BusinessDayStatus.OPEN;
    }

    /** {@code closedBy} is null when the system closed it. */
    public void close(Instant at, UUID closedBy) {
        this.status = BusinessDayStatus.CLOSED;
        this.closedAt = at;
        this.closedBy = closedBy;
    }
}
