package com.santhula.rms.printing.domain;

/** What is printed. RECEIPT: a bill (M1.4); TEST: the test receipt. Report types come with M1.5. */
public enum PrintJobType {
    RECEIPT,
    TEST,
    X_REPORT,
    Z_REPORT,
    SHIFT_CLOSE
}
