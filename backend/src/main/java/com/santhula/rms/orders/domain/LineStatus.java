package com.santhula.rms.orders.domain;

/** PENDING until the line is sent to the kitchen, then SENT. CANCELLED lines stay on the order for history. */
public enum LineStatus {
    PENDING,
    SENT,
    CANCELLED
}
