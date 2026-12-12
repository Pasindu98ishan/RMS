package com.santhula.rms.shifts.domain;

/** A business day is OPEN from its first order until day-end closes it (M1.5). */
public enum BusinessDayStatus {
    OPEN,
    CLOSED
}
