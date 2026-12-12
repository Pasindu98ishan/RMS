package com.santhula.rms.kitchen.domain;

import com.santhula.rms.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.UUID;

/** One order line on a KOT, with the quantity sent. The name, modifiers and note are read from the order line. */
@Entity
@Table(name = "kot_line")
public class KotLine extends BaseEntity {

    @Column(name = "branch_id", nullable = false)
    private UUID branchId;
    @Column(name = "kot_id", nullable = false)
    private UUID kotId;
    @Column(name = "order_line_id", nullable = false)
    private UUID orderLineId;
    @Column(nullable = false, precision = 10, scale = 3)
    private BigDecimal qty;
    @Column(nullable = false)
    private boolean cancelled;

    protected KotLine() {
    }

    public KotLine(UUID branchId, UUID kotId, UUID orderLineId, BigDecimal qty) {
        this.branchId = branchId;
        this.kotId = kotId;
        this.orderLineId = orderLineId;
        this.qty = qty;
    }

    public UUID getKotId() {
        return kotId;
    }

    public UUID getOrderLineId() {
        return orderLineId;
    }

    public BigDecimal getQty() {
        return qty;
    }

    public boolean isCancelled() {
        return cancelled;
    }
}
