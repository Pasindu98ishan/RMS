package com.santhula.rms.kitchen.domain;

import com.santhula.rms.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Kitchen order ticket: one per station per send (P1-KOT-01). A later send makes a new KOT for the new lines only.
 * KOT numbers restart each business day. KOTs stay with the order they were sent from, even after merge or split.
 *
 * <p>Status moves forward one step per tap (NEW, PREPARING, READY, HANDED_OVER) and each step stamps its time, so
 * {@code readyAt - sentAt} is the preparation time (P1-KDS-08). The last step can be undone for 10 s (P1-KDS-02).
 * CANCELLED is set by the system (M1.4), never by a tap.
 */
@Entity
@Table(name = "kot")
public class Kot extends BaseEntity {

    /** How long the last step can be undone. */
    public static final Duration UNDO_WINDOW = Duration.ofSeconds(10);

    @Column(name = "branch_id", nullable = false)
    private UUID branchId;
    @Column(name = "business_day_id", nullable = false)
    private UUID businessDayId;
    @Column(name = "kot_no", nullable = false)
    private int kotNo;
    @Column(name = "order_id", nullable = false)
    private UUID orderId;
    @Column(name = "kitchen_station_id", nullable = false)
    private UUID kitchenStationId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private KotStatus status = KotStatus.NEW;
    @Column(nullable = false)
    private boolean resent;
    @Column(name = "sent_at", nullable = false)
    private Instant sentAt;
    @Column(name = "preparing_at")
    private Instant preparingAt;
    @Column(name = "ready_at")
    private Instant readyAt;
    @Column(name = "handed_over_at")
    private Instant handedOverAt;

    protected Kot() {
    }

    public Kot(UUID branchId, UUID businessDayId, int kotNo, UUID orderId, UUID kitchenStationId, Instant sentAt, boolean resent) {
        this.branchId = branchId;
        this.businessDayId = businessDayId;
        this.kotNo = kotNo;
        this.orderId = orderId;
        this.kitchenStationId = kitchenStationId;
        this.sentAt = sentAt;
        this.resent = resent;
    }

    /** The status a tap moves this KOT to, or null when there is none (HANDED_OVER, CANCELLED). */
    public KotStatus nextStatus() {
        return switch (status) {
            case NEW -> KotStatus.PREPARING;
            case PREPARING -> KotStatus.READY;
            case READY -> KotStatus.HANDED_OVER;
            case HANDED_OVER, CANCELLED -> null;
        };
    }

    /** One step forward, stamping its time. The caller checks that {@code next} is {@link #nextStatus()}. */
    public void advance(KotStatus next, Instant at) {
        if (next != nextStatus()) {
            throw new IllegalStateException("KOT " + kotNo + " cannot go from " + status + " to " + next);
        }
        switch (next) {
            case PREPARING -> preparingAt = at;
            case READY -> readyAt = at;
            case HANDED_OVER -> handedOverAt = at;
            default -> throw new IllegalStateException(next.name());
        }
        status = next;
    }

    /** When the current status was entered by a tap; null for NEW and CANCELLED. */
    public Instant lastStepAt() {
        return switch (status) {
            case PREPARING -> preparingAt;
            case READY -> readyAt;
            case HANDED_OVER -> handedOverAt;
            default -> null;
        };
    }

    /** True while the last step can still be undone at {@code now} (less than 10 s after it). */
    public boolean canUndo(Instant now) {
        Instant at = lastStepAt();
        return at != null && now.isBefore(at.plus(UNDO_WINDOW));
    }

    /** Puts the KOT one step back and clears that step's time. */
    public void undo() {
        switch (status) {
            case PREPARING -> {
                preparingAt = null;
                status = KotStatus.NEW;
            }
            case READY -> {
                readyAt = null;
                status = KotStatus.PREPARING;
            }
            case HANDED_OVER -> {
                handedOverAt = null;
                status = KotStatus.READY;
            }
            default -> throw new IllegalStateException("Nothing to undo on a " + status + " KOT");
        }
    }

    public UUID getBranchId() {
        return branchId;
    }

    public UUID getBusinessDayId() {
        return businessDayId;
    }

    public int getKotNo() {
        return kotNo;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public UUID getKitchenStationId() {
        return kitchenStationId;
    }

    public KotStatus getStatus() {
        return status;
    }

    public boolean isResent() {
        return resent;
    }

    public Instant getSentAt() {
        return sentAt;
    }

    public Instant getPreparingAt() {
        return preparingAt;
    }

    public Instant getReadyAt() {
        return readyAt;
    }

    public Instant getHandedOverAt() {
        return handedOverAt;
    }
}
