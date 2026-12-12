package com.santhula.rms.orders.domain;

/** Kind of order (P1-ORD-01). CREDIT follows the rules of its {@link ServiceMode} (m1.2-scope.md §3.8). */
public enum OrderType {
    DINE_IN,
    TAKEAWAY,
    DELIVERY,
    CREDIT
}
