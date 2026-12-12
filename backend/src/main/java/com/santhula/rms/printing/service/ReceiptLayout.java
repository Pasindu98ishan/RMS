package com.santhula.rms.printing.service;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * The receipt layout of P1-BILL-07 for 80 mm paper (48 characters): restaurant details, bill no, order no, date and time,
 * cashier, terminal, order type, table or customer, price list, lines (with modifiers), subtotal, service charge, discount
 * (type), total, tenders and change. English only (client decision), plain text, money with 2 decimals. M1.3 uses it for
 * the test receipt with a sample bill; M1.4 fills it with real bills.
 */
public final class ReceiptLayout {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);

    /** One sold line: quantity, name, the amount of the line, and the modifier names printed under it. */
    public record Line(int qty, String name, BigDecimal amount, List<String> modifiers) {
    }

    /** A payment: method (CASH, CARD...) and amount. */
    public record Tender(String method, BigDecimal amount) {
    }

    /** Everything a receipt shows. {@code discountLabel} null = no discount line; {@code reprint} adds REPRINT (M1.4). */
    public record ReceiptData(String restaurantName, String address, String phone, String footer, String billNo, int orderNo,
                              ZonedDateTime at, String cashier, String terminal, String orderType, String tableOrCustomer,
                              String priceList, List<Line> lines, BigDecimal subtotal, BigDecimal serviceCharge, String discountLabel,
                              BigDecimal discount, BigDecimal total, List<Tender> tenders, BigDecimal change, boolean openDrawer,
                              boolean reprint, String banner) {
    }

    private ReceiptLayout() {
    }

    public static ReceiptDocument build(ReceiptData d) {
        ReceiptDocument.Builder b = ReceiptDocument.builder(ReceiptDocument.WIDTH_80MM);
        if (d.openDrawer()) {
            b.drawerKick();   // open the drawer first, while the receipt prints
        }
        if (d.banner() != null) {
            b.text(d.banner(), "CENTER", true, false);
        }
        b.text(d.restaurantName(), "CENTER", true, true);
        if (notBlank(d.address())) {
            b.center(d.address());
        }
        if (notBlank(d.phone())) {
            b.center("Tel: " + d.phone());
        }
        if (d.reprint()) {
            b.text("*** REPRINT ***", "CENTER", true, false);
        }
        b.rule();
        b.columns("Bill No: " + d.billNo(), "Order: " + d.orderNo());
        b.columns(WHEN.format(d.at()), d.orderType());
        b.columns("Cashier: " + d.cashier(), d.terminal());
        if (notBlank(d.tableOrCustomer())) {
            b.text(d.tableOrCustomer());
        }
        b.text("Price list: " + d.priceList());
        b.rule();
        for (Line l : d.lines()) {
            b.columns(l.qty() + " x " + l.name(), money(l.amount()));
            for (String m : l.modifiers()) {
                b.text("    + " + m);
            }
        }
        b.rule();
        b.columns("Subtotal", money(d.subtotal()));
        if (d.serviceCharge() != null && d.serviceCharge().signum() != 0) {
            b.columns("Service charge", money(d.serviceCharge()));
        }
        if (d.discountLabel() != null && d.discount() != null && d.discount().signum() != 0) {
            b.columns("Discount (" + d.discountLabel() + ")", "-" + money(d.discount()));
        }
        b.rule("=");
        b.columns("TOTAL", money(d.total()), true);
        b.rule("=");
        for (Tender t : d.tenders()) {
            b.columns(t.method(), money(t.amount()));
        }
        if (d.change() != null && d.change().signum() != 0) {
            b.columns("Change", money(d.change()));
        }
        b.feed(1);
        if (notBlank(d.footer())) {
            b.center(d.footer());
        }
        b.feed(3).cut();
        return b.build();
    }

    /** 1234.5 -> "1,234.50". */
    public static String money(BigDecimal amount) {
        DecimalFormat f = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ROOT));
        return f.format(amount == null ? BigDecimal.ZERO : amount);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
