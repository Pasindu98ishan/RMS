package com.santhula.rms.orders.domain;

import java.util.EnumSet;
import java.util.Set;

/** Every order status of Phase 1, defined now so later milestones don't change the enum (m1.2-scope.md §4). */
public enum OrderStatus {
    OPEN,
    SENT_TO_KITCHEN,
    PREPARING,
    READY,
    SERVED,
    ASSIGNED,
    PICKED_UP,
    DELIVERED,
    BILLED,
    BILL_PRINTED,
    PAID,
    HANDED_OVER,
    SETTLED,
    CHARGED_TO_ACCOUNT,
    CLOSED,
    MERGED,
    VOID;

    /** Statuses after which nothing happens to the order any more; the live order lists leave them out. */
    public static final Set<OrderStatus> FINAL = EnumSet.of(CLOSED, HANDED_OVER, SETTLED, CHARGED_TO_ACCOUNT, MERGED, VOID);

    public boolean isFinal() {
        return FINAL.contains(this);
    }
}
