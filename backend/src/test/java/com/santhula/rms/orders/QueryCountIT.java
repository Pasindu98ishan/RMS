package com.santhula.rms.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * P1-NFR-01 (save + KOT within 3 s): the number of SQL statements of the hot order requests must not grow with the
 * number of orders or tables (no N+1). A quiet machine does create / add line / send in under 150 ms; what made them
 * slow under load was the statement count, so it is pinned here.
 */
@TestPropertySource(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
class QueryCountIT extends OrderTestSupport {

    @Autowired
    EntityManagerFactory emf;

    private Statistics stats() {
        return emf.unwrap(SessionFactory.class).getStatistics();
    }

    private long statementsOf(Runnable call) {
        stats().clear();
        call.run();
        return stats().getPrepareStatementCount();
    }

    private void openOrders(int count) throws Exception {
        for (int i = 0; i < count; i++) {
            JsonNode order = add(cashier, dineIn(cashier, table("Q" + System.nanoTime() % 100000 + i)), rice, 1);
            if (i % 2 == 0) {
                sent(cashier, order);
            }
        }
    }

    @Test
    void P1_NFR_01_listOrdersAndTableStatus_statementCountDoesNotGrowWithTheNumberOfOrders() throws Exception {
        openOrders(2);
        long listSmall = statementsOf(() -> call("/orders"));
        long statusSmall = statementsOf(() -> call("/tables/status"));
        openOrders(8);
        long listBig = statementsOf(() -> call("/orders"));
        long statusBig = statementsOf(() -> call("/tables/status"));
        assertThat(listBig).as("GET /orders with 10 orders vs 2").isLessThanOrEqualTo(listSmall + 2);
        assertThat(statusBig).as("GET /tables/status with 10 orders vs 2").isLessThanOrEqualTo(statusSmall + 2);
        assertThat(listBig).isLessThanOrEqualTo(25);
        assertThat(statusBig).isLessThanOrEqualTo(25);
    }

    @Test
    void P1_NFR_01_createAddLineAndSend_useAFewDozenStatements_atMost() throws Exception {
        String t = table("QC1");
        long create = statementsOf(() -> unchecked(() -> dineIn(cashier, t)));
        JsonNode order = dineIn(cashier, table("QC2"));
        long[] counts = new long[2];
        JsonNode[] holder = new JsonNode[1];
        counts[0] = statementsOf(() -> unchecked(() -> holder[0] = add(cashier, order, burger, 2, mild, cheese)));
        counts[1] = statementsOf(() -> unchecked(() -> sent(cashier, holder[0])));
        assertThat(create).as("createOrder").isLessThanOrEqualTo(30);
        assertThat(counts[0]).as("addOrderLine with modifiers").isLessThanOrEqualTo(35);
        assertThat(counts[1]).as("sendOrderToKitchen").isLessThanOrEqualTo(40);
    }

    private void call(String path) {
        unchecked(() -> doGet(cashier, path).andExpect(status().isOk()));
    }

    private interface Thrower {
        void run() throws Exception;
    }

    private static void unchecked(Thrower t) {
        try {
            t.run();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
