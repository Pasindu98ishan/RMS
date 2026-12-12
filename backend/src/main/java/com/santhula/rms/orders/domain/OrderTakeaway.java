package com.santhula.rms.orders.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Takeaway data of an order (P1-TKW-01): a customer name or a token number typed by the cashier, or both. */
@Entity
@Table(name = "order_takeaway")
public class OrderTakeaway extends OrderPart {

    @Column(name = "takeaway_name")
    private String takeawayName;
    @Column(name = "token_no")
    private String tokenNo;

    protected OrderTakeaway() {
    }

    OrderTakeaway(CustomerOrder order, String takeawayName, String tokenNo) {
        super(order);
        this.takeawayName = takeawayName;
        this.tokenNo = tokenNo;
    }

    void rename(String takeawayName) {
        this.takeawayName = takeawayName;
    }

    public String getTakeawayName() {
        return takeawayName;
    }

    public String getTokenNo() {
        return tokenNo;
    }
}
