package com.santhula.rms.orders.domain;

/** Derived, never stored (m1.2-scope.md §3.12). BILL_PRINTED arrives with bills in M1.4. */
public enum TableStatus {
    FREE,
    OCCUPIED,
    BILL_PRINTED
}
