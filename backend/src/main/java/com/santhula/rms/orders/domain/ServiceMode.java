package com.santhula.rms.orders.domain;

/**
 * How an order is served. Stored only on CREDIT orders; for the other types it equals the type
 * ({@link CustomerOrder#mode()}).
 */
public enum ServiceMode {
    DINE_IN,
    TAKEAWAY,
    DELIVERY
}
