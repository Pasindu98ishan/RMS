package com.santhula.rms.kitchen.domain;

/** Kitchen ticket status (P1-KOT-01). Always NEW in M1.2; the kitchen screen moves it on in M1.3. */
public enum KotStatus {
    NEW,
    PREPARING,
    READY,
    HANDED_OVER,
    CANCELLED
}
