package com.santhula.rms.orders.domain;

/** How a cancelled sent line is booked (M1.4): food thrown away, or put back and reusable. */
public enum CancelClass {
    WASTAGE,
    REUSABLE
}
