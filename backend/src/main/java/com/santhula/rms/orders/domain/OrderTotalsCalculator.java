package com.santhula.rms.orders.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;

/**
 * Order totals by ADR-002: service charge first, then discount, no tax for now. Every computed amount is rounded to
 * 2 decimals half-up and the total is the sum of the rounded parts, so a printed bill always adds up. The client
 * never calculates money (m1.2-scope.md §3.9).
 */
public final class OrderTotalsCalculator {

    public static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    public record Totals(BigDecimal subtotal, BigDecimal serviceCharge, BigDecimal discountTotal, BigDecimal taxTotal,
                         BigDecimal total) {
    }

    private OrderTotalsCalculator() {
    }

    /**
     * @param lineAmounts   amounts of the lines that count (not cancelled)
     * @param scRate        service charge percent snapshotted on the order
     * @param discountTotal discounts (0.00 until M1.4)
     * @param taxRate       tax percent (0.00, client decision)
     * @param deliveryFee   delivery fee, or null; added after service charge, not charged service charge on
     */
    public static Totals calculate(Collection<BigDecimal> lineAmounts, BigDecimal scRate, BigDecimal discountTotal,
                                   BigDecimal taxRate, BigDecimal deliveryFee) {
        BigDecimal subtotal = lineAmounts.stream().reduce(ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
        BigDecimal serviceCharge = percent(subtotal, scRate);
        BigDecimal discount = discountTotal.setScale(2, RoundingMode.HALF_UP);
        BigDecimal tax = percent(subtotal.add(serviceCharge).subtract(discount), taxRate);
        BigDecimal fee = deliveryFee == null ? ZERO : deliveryFee.setScale(2, RoundingMode.HALF_UP);
        BigDecimal total = subtotal.add(serviceCharge).subtract(discount).add(tax).add(fee);
        return new Totals(subtotal, serviceCharge, discount, tax, total);
    }

    private static BigDecimal percent(BigDecimal base, BigDecimal rate) {
        return base.multiply(rate).divide(HUNDRED, 2, RoundingMode.HALF_UP);
    }
}
