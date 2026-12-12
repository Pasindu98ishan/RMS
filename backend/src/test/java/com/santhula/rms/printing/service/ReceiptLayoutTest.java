package com.santhula.rms.printing.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The P1-BILL-07 receipt layout as a document for the agent (m1.3-scope.md decision 9). */
class ReceiptLayoutTest {

    private static ReceiptLayout.ReceiptData data(boolean cash, boolean reprint) {
        return new ReceiptLayout.ReceiptData("Santhula Hotel", "Netolpitiya", "047 222 1234", "Thank you, come again!", "000123", 42,
                ZonedDateTime.of(2026, 12, 1, 19, 30, 0, 0, ZoneId.of("Asia/Colombo")), "Nimal Perera", "Cashier POS 1", "DINE-IN",
                "Table 7", "LOCAL",
                List.of(new ReceiptLayout.Line(2, "Chicken Fried Rice", new BigDecimal("1700.00"), List.of("Extra egg")),
                        new ReceiptLayout.Line(1, "Lime Juice", new BigDecimal("350.00"), List.of())),
                new BigDecimal("2050.00"), new BigDecimal("205.00"), "Staff 10%", new BigDecimal("225.50"), new BigDecimal("2029.50"),
                List.of(new ReceiptLayout.Tender("CASH", new BigDecimal("2500.00"))), new BigDecimal("470.50"), cash, reprint, null);
    }

    @Test
    void P1_BILL_07_receiptCarriesEveryField_in48Columns_endsWithACut() {
        ReceiptDocument doc = ReceiptLayout.build(data(true, false));
        assertThat(doc.width()).isEqualTo(48);
        assertThat(doc.elements().get(0).type()).isEqualTo("DRAWER_KICK");   // cash: the drawer opens first
        assertThat(doc.elements().get(doc.elements().size() - 1).type()).isEqualTo("CUT");
        String all = doc.elements().stream().map(e -> e.text() + "|" + e.left() + "|" + e.right()).reduce("", (a, b) -> a + "\n" + b);
        assertThat(all).contains("Santhula Hotel", "Netolpitiya", "Tel: 047 222 1234", "Bill No: 000123", "Order: 42", "2026-12-01 19:30",
                "DINE-IN", "Cashier: Nimal Perera", "Cashier POS 1", "Table 7", "Price list: LOCAL", "2 x Chicken Fried Rice", "1,700.00",
                "+ Extra egg", "Subtotal", "2,050.00", "Service charge", "205.00", "Discount (Staff 10%)", "-225.50", "TOTAL", "2,029.50",
                "CASH", "2,500.00", "Change", "470.50", "Thank you, come again!");
        assertThat(all).doesNotContain("REPRINT");
    }

    @Test
    void P1_BILL_05_noDrawerKickWithoutCash_reprintMark_andTheJsonShapeOfTheContract() throws Exception {
        ReceiptDocument doc = ReceiptLayout.build(data(false, true));
        assertThat(doc.elements()).noneMatch(e -> e.type().equals("DRAWER_KICK"));
        assertThat(doc.elements()).anyMatch(e -> "*** REPRINT ***".equals(e.text()));
        String json = new ObjectMapper().writeValueAsString(doc);
        assertThat(json).contains("\"type\":\"RULE\",\"char\":\"=\"").contains("\"type\":\"FEED\",\"lines\":3").doesNotContain("null");
        assertThat(ReceiptLayout.money(new BigDecimal("1234567.5"))).isEqualTo("1,234,567.50");
    }
}
