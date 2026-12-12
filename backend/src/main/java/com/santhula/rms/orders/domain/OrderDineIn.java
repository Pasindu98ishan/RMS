package com.santhula.rms.orders.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * Dine-in data of an order (P1-DIN-01): table, guests, waiter. {@code releasedAt} is set when the order frees the
 * table (closed, merged, voided, charged to account); until then the table counts as occupied by this order.
 */
@Entity
@Table(name = "order_dine_in")
public class OrderDineIn extends OrderPart {

    @Column(name = "table_id", nullable = false)
    private UUID tableId;
    @Column(nullable = false)
    private int guests;
    @Column(name = "waiter_name")
    private String waiterName;
    @Column(name = "released_at")
    private Instant releasedAt;

    protected OrderDineIn() {
    }

    OrderDineIn(CustomerOrder order, UUID tableId, int guests, String waiterName) {
        super(order);
        this.tableId = tableId;
        this.guests = guests;
        this.waiterName = waiterName;
    }

    void update(int guests, String waiterName) {
        this.guests = guests;
        this.waiterName = waiterName;
    }

    void moveTo(UUID tableId) {
        this.tableId = tableId;
    }

    void release(Instant at) {
        this.releasedAt = at;
    }

    public UUID getTableId() {
        return tableId;
    }

    public int getGuests() {
        return guests;
    }

    public String getWaiterName() {
        return waiterName;
    }

    public Instant getReleasedAt() {
        return releasedAt;
    }
}
