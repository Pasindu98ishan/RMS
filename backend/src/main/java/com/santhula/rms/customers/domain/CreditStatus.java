package com.santhula.rms.customers.domain;

/** P1-CRD-01: a BLOCKED customer cannot get new credit orders. */
public enum CreditStatus {
    ACTIVE,
    BLOCKED
}
