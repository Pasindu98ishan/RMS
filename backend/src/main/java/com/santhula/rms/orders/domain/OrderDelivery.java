package com.santhula.rms.orders.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * Delivery data of an order (P1-DEL-01..03). The address is where this order goes (pre-filled from the customer,
 * may differ). The fee is copied from the area when the order is created, like line prices.
 */
@Entity
@Table(name = "order_delivery")
public class OrderDelivery extends OrderPart {

    @Column(nullable = false)
    private String address;
    @Column(name = "delivery_area_id", nullable = false)
    private UUID deliveryAreaId;
    @Column(name = "delivery_fee", nullable = false, precision = 12, scale = 2)
    private BigDecimal deliveryFee;
    @Column(name = "rider_id")
    private UUID riderId;

    protected OrderDelivery() {
    }

    OrderDelivery(CustomerOrder order, String address, UUID deliveryAreaId, BigDecimal deliveryFee) {
        super(order);
        this.address = address;
        this.deliveryAreaId = deliveryAreaId;
        this.deliveryFee = deliveryFee;
    }

    void update(String address, UUID deliveryAreaId, BigDecimal deliveryFee) {
        this.address = address;
        this.deliveryAreaId = deliveryAreaId;
        this.deliveryFee = deliveryFee;
    }

    void assignRider(UUID riderId) {
        this.riderId = riderId;
    }

    public String getAddress() {
        return address;
    }

    public UUID getDeliveryAreaId() {
        return deliveryAreaId;
    }

    public BigDecimal getDeliveryFee() {
        return deliveryFee;
    }

    public UUID getRiderId() {
        return riderId;
    }
}
