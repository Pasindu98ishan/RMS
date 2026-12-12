package com.santhula.rms.orders.domain;

import jakarta.persistence.Column;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.OneToOne;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedBy;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

/**
 * Base of the 1:1 tables that hold one kind of order's data (order_dine_in, order_takeaway, order_delivery). The
 * key is the order's id. A part belongs to the order aggregate: it is saved with the order and has no version of
 * its own (the order's version covers it).
 */
@MappedSuperclass
@EntityListeners(AuditingEntityListener.class)
public abstract class OrderPart {

    @Id
    @Column(name = "order_id")
    private UUID orderId;

    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id")
    private CustomerOrder order;

    @Column(name = "branch_id", nullable = false)
    private UUID branchId;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @CreatedBy
    @Column(name = "created_by", updatable = false)
    private UUID createdBy;
    @LastModifiedBy
    @Column(name = "updated_by")
    private UUID updatedBy;

    protected OrderPart() {
    }

    protected OrderPart(CustomerOrder order) {
        this.order = order;
        this.branchId = order.getBranchId();
    }

    public UUID getOrderId() {
        return orderId;
    }

    public CustomerOrder getOrder() {
        return order;
    }
}
