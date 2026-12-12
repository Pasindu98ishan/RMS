package com.santhula.rms.orders.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.domain.Persistable;

/**
 * One status change of an order (append-only: the app role may not UPDATE or DELETE this table). The row for a new
 * order has no {@code fromStatus}.
 */
@Entity
@Table(name = "order_status_history")
public class OrderStatusHistory implements Persistable<UUID> {

    @Id
    private UUID id = UUID.randomUUID();
    @Column(name = "branch_id", nullable = false)
    private UUID branchId;
    @Column(name = "order_id", nullable = false)
    private UUID orderId;
    @Enumerated(EnumType.STRING)
    @Column(name = "from_status")
    private OrderStatus fromStatus;
    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false)
    private OrderStatus toStatus;
    @Column(nullable = false)
    private Instant at;
    @Column(name = "by_user")
    private UUID byUser;
    @Column(name = "terminal_id")
    private UUID terminalId;

    protected OrderStatusHistory() {
    }

    public OrderStatusHistory(UUID branchId, UUID orderId, OrderStatus fromStatus, OrderStatus toStatus, Instant at,
                              UUID byUser, UUID terminalId) {
        this.branchId = branchId;
        this.orderId = orderId;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.at = at;
        this.byUser = byUser;
        this.terminalId = terminalId;
    }

    @Override
    public UUID getId() {
        return id;
    }

    /** Append-only: every instance is a new row. */
    @Override
    public boolean isNew() {
        return true;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public OrderStatus getFromStatus() {
        return fromStatus;
    }

    public OrderStatus getToStatus() {
        return toStatus;
    }

    public Instant getAt() {
        return at;
    }
}
