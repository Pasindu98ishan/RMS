package com.santhula.rms.orders.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The order status mapping from the kitchen (m1.3-scope.md section 1, decision 4, P1-ORD-09): every case. */
class OrderKitchenStatusTest {

    private static OrderStatus t(ServiceMode mode, OrderStatus current, boolean rider, List<String> kots) {
        return OrderKitchenStatus.target(mode, current, rider, kots, null, false);
    }

    @Test
    void P1_ORD_09_takeawayAndDelivery_preparingOnFirstStart_readyWhenAllReady_cancelledDoesNotHoldBack() {
        for (ServiceMode mode : List.of(ServiceMode.TAKEAWAY, ServiceMode.DELIVERY)) {
            assertThat(t(mode, OrderStatus.SENT_TO_KITCHEN, false, List.of("NEW", "NEW"))).isEqualTo(OrderStatus.SENT_TO_KITCHEN);
            assertThat(t(mode, OrderStatus.SENT_TO_KITCHEN, false, List.of("PREPARING", "NEW"))).isEqualTo(OrderStatus.PREPARING);
            assertThat(t(mode, OrderStatus.PREPARING, false, List.of("READY", "PREPARING"))).isEqualTo(OrderStatus.PREPARING);
            assertThat(t(mode, OrderStatus.PREPARING, false, List.of("READY", "READY"))).isEqualTo(OrderStatus.READY);
            assertThat(t(mode, OrderStatus.PREPARING, false, List.of("READY", "CANCELLED"))).isEqualTo(OrderStatus.READY);
            assertThat(t(mode, OrderStatus.PREPARING, false, List.of("READY", "HANDED_OVER"))).isEqualTo(OrderStatus.READY);
            // undo: back from READY to PREPARING, and from PREPARING to SENT_TO_KITCHEN
            assertThat(t(mode, OrderStatus.READY, false, List.of("READY", "PREPARING"))).isEqualTo(OrderStatus.PREPARING);
            assertThat(t(mode, OrderStatus.PREPARING, false, List.of("NEW", "NEW"))).isEqualTo(OrderStatus.SENT_TO_KITCHEN);
            // statuses past the kitchen are left alone
            for (OrderStatus later : List.of(OrderStatus.OPEN, OrderStatus.ASSIGNED, OrderStatus.PICKED_UP, OrderStatus.DELIVERED, OrderStatus.MERGED)) {
                assertThat(t(mode, later, false, List.of("READY"))).isEqualTo(later);
            }
            // only cancelled KOTs: nothing changes
            assertThat(t(mode, OrderStatus.PREPARING, false, List.of("CANCELLED"))).isEqualTo(OrderStatus.PREPARING);
        }
        assertThat(t(ServiceMode.DELIVERY, OrderStatus.PREPARING, true, List.of("READY"))).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(t(ServiceMode.TAKEAWAY, OrderStatus.PREPARING, true, List.of("READY"))).isEqualTo(OrderStatus.READY);
    }

    @Test
    void P1_ORD_09_dineIn_keepsSentWhileCooking_servedWhenAllHandedOver_undoPutsItBack() {
        assertThat(t(ServiceMode.DINE_IN, OrderStatus.SENT_TO_KITCHEN, false, List.of("PREPARING", "READY"))).isEqualTo(OrderStatus.SENT_TO_KITCHEN);
        assertThat(t(ServiceMode.DINE_IN, OrderStatus.SENT_TO_KITCHEN, false, List.of("READY", "READY"))).isEqualTo(OrderStatus.SENT_TO_KITCHEN);
        assertThat(t(ServiceMode.DINE_IN, OrderStatus.SENT_TO_KITCHEN, false, List.of("HANDED_OVER", "READY"))).isEqualTo(OrderStatus.SENT_TO_KITCHEN);
        assertThat(t(ServiceMode.DINE_IN, OrderStatus.SENT_TO_KITCHEN, false, List.of("HANDED_OVER", "CANCELLED"))).isEqualTo(OrderStatus.SERVED);
        assertThat(OrderKitchenStatus.target(ServiceMode.DINE_IN, OrderStatus.SERVED, false, List.of("HANDED_OVER", "READY"), "HANDED_OVER", true))
                .isEqualTo(OrderStatus.SENT_TO_KITCHEN);
        // served by hand stays served when a KOT moves on later
        assertThat(OrderKitchenStatus.target(ServiceMode.DINE_IN, OrderStatus.SERVED, false, List.of("READY", "NEW"), "PREPARING", false))
                .isEqualTo(OrderStatus.SERVED);
    }

    @Test
    void P1_KDS_03_readyMeansAReadyKotAndNoStationStillWorking() {
        assertThat(OrderKitchenStatus.ready(List.of("READY", "READY"))).isTrue();
        assertThat(OrderKitchenStatus.ready(List.of("READY", "HANDED_OVER", "CANCELLED"))).isTrue();
        assertThat(OrderKitchenStatus.ready(List.of("READY", "PREPARING"))).isFalse();
        assertThat(OrderKitchenStatus.ready(List.of("READY", "NEW"))).isFalse();
        assertThat(OrderKitchenStatus.ready(List.of("HANDED_OVER"))).isFalse();
        assertThat(OrderKitchenStatus.ready(List.of())).isFalse();
    }

    // ------------------------------------------------------------------ CR-3 counter items

    private static OrderStatus send(ServiceMode mode, OrderStatus current, boolean rider, boolean madeKots, List<String> kots) {
        return OrderKitchenStatus.afterSend(mode, current, rider, madeKots, kots);
    }

    @Test
    void P1_KOT_01_P1_ORD_09_CR3_afterSend_kitchenLinesGoToTheKitchen_counterOnlyNeedsNoKitchen() {
        for (ServiceMode mode : ServiceMode.values()) {
            // a send that made KOTs: as before (a served dine-in order goes back to the kitchen)
            assertThat(send(mode, OrderStatus.OPEN, false, true, List.of("NEW"))).isEqualTo(OrderStatus.SENT_TO_KITCHEN);
            // statuses past OPEN / SERVED are left alone
            assertThat(send(mode, OrderStatus.PREPARING, false, true, List.of("NEW"))).isEqualTo(OrderStatus.PREPARING);
            assertThat(send(mode, OrderStatus.READY, false, false, List.of())).isEqualTo(OrderStatus.READY);
        }
        assertThat(send(ServiceMode.DINE_IN, OrderStatus.SERVED, false, true, List.of("HANDED_OVER", "NEW"))).isEqualTo(OrderStatus.SENT_TO_KITCHEN);
        // only counter lines, nothing ever went to a kitchen
        assertThat(send(ServiceMode.DINE_IN, OrderStatus.OPEN, false, false, List.of())).isEqualTo(OrderStatus.SERVED);
        assertThat(send(ServiceMode.TAKEAWAY, OrderStatus.OPEN, false, false, List.of())).isEqualTo(OrderStatus.READY);
        assertThat(send(ServiceMode.DELIVERY, OrderStatus.OPEN, false, false, List.of())).isEqualTo(OrderStatus.READY);
        assertThat(send(ServiceMode.DELIVERY, OrderStatus.OPEN, true, false, List.of())).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(send(ServiceMode.DINE_IN, OrderStatus.OPEN, false, false, List.of("CANCELLED"))).isEqualTo(OrderStatus.SERVED);
        // only counter lines added to an order that has KOTs: its status stays as the kitchen has it
        assertThat(send(ServiceMode.DINE_IN, OrderStatus.SERVED, false, false, List.of("HANDED_OVER"))).isEqualTo(OrderStatus.SERVED);
        assertThat(send(ServiceMode.DINE_IN, OrderStatus.OPEN, false, false, List.of("NEW"))).isEqualTo(OrderStatus.SENT_TO_KITCHEN);
        assertThat(send(ServiceMode.TAKEAWAY, OrderStatus.OPEN, false, false, List.of("READY"))).isEqualTo(OrderStatus.READY);
    }

    @Test
    void P1_KDS_03_CR3_kitchenReady_counterLinesNeverCount_counterOnlyTakeawayAndDeliveryAreReady() {
        // KOT rule unchanged
        assertThat(OrderKitchenStatus.kitchenReady(ServiceMode.DINE_IN, OrderStatus.SENT_TO_KITCHEN, true, List.of("READY"))).isTrue();
        assertThat(OrderKitchenStatus.kitchenReady(ServiceMode.TAKEAWAY, OrderStatus.PREPARING, true, List.of("READY", "PREPARING"))).isFalse();
        // counter only (no live KOT)
        assertThat(OrderKitchenStatus.kitchenReady(ServiceMode.TAKEAWAY, OrderStatus.READY, true, List.of())).isTrue();
        assertThat(OrderKitchenStatus.kitchenReady(ServiceMode.DELIVERY, OrderStatus.ASSIGNED, true, List.of("CANCELLED"))).isTrue();
        assertThat(OrderKitchenStatus.kitchenReady(ServiceMode.DINE_IN, OrderStatus.SERVED, true, List.of())).isFalse();
        assertThat(OrderKitchenStatus.kitchenReady(ServiceMode.TAKEAWAY, OrderStatus.OPEN, false, List.of())).isFalse();   // nothing sent
        assertThat(OrderKitchenStatus.kitchenReady(ServiceMode.TAKEAWAY, OrderStatus.HANDED_OVER, true, List.of())).isFalse();   // final
    }
}
