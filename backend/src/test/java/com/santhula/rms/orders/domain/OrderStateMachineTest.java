package com.santhula.rms.orders.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.santhula.rms.common.error.ApiException;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The state machine of m1.2-scope.md §4 (P1-ORD-09): every (mode, status, held, lines) state is checked for what
 * it allows, and every action that is not allowed is 409 with a readable message.
 */
class OrderStateMachineTest {

    private static OrderStateMachine.State state(ServiceMode mode, OrderStatus status, boolean held, int pending, int active,
                                                 boolean anySent, boolean rider) {
        return new OrderStateMachine.State(mode, status, held, pending, active, anySent, rider);
    }

    @Test
    void P1_ORD_09_everyActionOfEveryState_isLegalOrA409() {
        int checked = 0;
        for (ServiceMode mode : ServiceMode.values()) {
            for (OrderStatus status : OrderStatus.values()) {
                for (boolean held : new boolean[] {false, true}) {
                    for (int pending : new int[] {0, 2}) {
                        for (boolean rider : new boolean[] {false, true}) {
                            var s = state(mode, status, held, pending, pending + 1, !held && pending == 0, rider);
                            Set<OrderAction> legal = OrderStateMachine.legal(s);
                            for (OrderAction action : OrderAction.values()) {
                                checked++;
                                if (legal.contains(action)) {
                                    OrderStateMachine.require(action, s);
                                } else {
                                    assertThatThrownBy(() -> OrderStateMachine.require(action, s)).isInstanceOf(ApiException.class)
                                            .satisfies(e -> {
                                                ApiException a = (ApiException) e;
                                                assertThat(a.getStatus().value()).isEqualTo(409);
                                                assertThat(a.getCode()).isIn("ILLEGAL_STATUS_TRANSITION", "ORDER_HELD");
                                                assertThat(a.getMessage()).isNotBlank().endsWith(".");
                                            });
                                }
                            }
                        }
                    }
                }
            }
        }
        assertThat(checked).isEqualTo(3 * 17 * 2 * 2 * 2 * OrderAction.values().length);
    }

    @Test
    void P1_ORD_09_dineIn_transitionTable() {
        // OPEN with pending lines: edit, send, hold
        Set<OrderAction> open = OrderStateMachine.legal(state(ServiceMode.DINE_IN, OrderStatus.OPEN, false, 1, 1, false, false));
        assertThat(open).contains(OrderAction.UPDATE_ORDER, OrderAction.ADD_LINE, OrderAction.EDIT_LINES, OrderAction.CHANGE_PRICE_LIST,
                OrderAction.SEND_TO_KITCHEN, OrderAction.HOLD, OrderAction.MOVE_TABLE, OrderAction.MERGE)
                .doesNotContain(OrderAction.MARK_SERVED, OrderAction.RECALL, OrderAction.SPLIT, OrderAction.ASSIGN_RIDER);
        // SENT_TO_KITCHEN with everything sent: serve, add, no send, no hold
        Set<OrderAction> sent = OrderStateMachine.legal(state(ServiceMode.DINE_IN, OrderStatus.SENT_TO_KITCHEN, false, 0, 2, true, false));
        assertThat(sent).contains(OrderAction.MARK_SERVED, OrderAction.ADD_LINE, OrderAction.SPLIT)
                .doesNotContain(OrderAction.SEND_TO_KITCHEN, OrderAction.HOLD, OrderAction.EDIT_LINES);
        // SENT again with new pending lines: send more
        assertThat(OrderStateMachine.legal(state(ServiceMode.DINE_IN, OrderStatus.SENT_TO_KITCHEN, false, 1, 3, true, false)))
                .contains(OrderAction.SEND_TO_KITCHEN);
        // SERVED: add + send; not served again
        Set<OrderAction> served = OrderStateMachine.legal(state(ServiceMode.DINE_IN, OrderStatus.SERVED, false, 1, 2, true, false));
        assertThat(served).contains(OrderAction.SEND_TO_KITCHEN, OrderAction.ADD_LINE).doesNotContain(OrderAction.MARK_SERVED);
        // MERGED and later statuses: nothing
        for (OrderStatus status : EnumSet.of(OrderStatus.MERGED, OrderStatus.VOID, OrderStatus.CLOSED, OrderStatus.PAID, OrderStatus.BILL_PRINTED)) {
            assertThat(OrderStateMachine.legal(state(ServiceMode.DINE_IN, status, false, 0, 1, true, false))).as(status.name()).isEmpty();
        }
        // a single line cannot be split off
        assertThat(OrderStateMachine.legal(state(ServiceMode.DINE_IN, OrderStatus.OPEN, false, 1, 1, false, false))).doesNotContain(OrderAction.SPLIT);
    }

    @Test
    void P1_TKW_02_takeaway_neverSendsInM12_andDeliveryDispatchFollowsTheStatuses() {
        assertThat(OrderStateMachine.legal(state(ServiceMode.TAKEAWAY, OrderStatus.OPEN, false, 3, 3, false, false)))
                .contains(OrderAction.HOLD, OrderAction.ADD_LINE, OrderAction.EDIT_LINES).doesNotContain(OrderAction.SEND_TO_KITCHEN);
        assertThatThrownBy(() -> OrderStateMachine.require(OrderAction.SEND_TO_KITCHEN, state(ServiceMode.TAKEAWAY, OrderStatus.OPEN, false, 3, 3, false, false)))
                .hasMessage("Takeaway orders are sent to the kitchen only after payment.");

        for (OrderStatus cooking : EnumSet.of(OrderStatus.SENT_TO_KITCHEN, OrderStatus.PREPARING, OrderStatus.READY)) {
            assertThat(OrderStateMachine.legal(state(ServiceMode.DELIVERY, cooking, false, 0, 1, true, false))).as(cooking.name())
                    .contains(OrderAction.ASSIGN_RIDER).doesNotContain(OrderAction.MARK_PICKED_UP, OrderAction.MARK_DELIVERED);
        }
        assertThat(OrderStateMachine.legal(state(ServiceMode.DELIVERY, OrderStatus.READY, false, 0, 1, true, true))).contains(OrderAction.MARK_PICKED_UP);
        assertThat(OrderStateMachine.legal(state(ServiceMode.DELIVERY, OrderStatus.ASSIGNED, false, 0, 1, true, true)))
                .contains(OrderAction.ASSIGN_RIDER, OrderAction.MARK_PICKED_UP);
        assertThat(OrderStateMachine.legal(state(ServiceMode.DELIVERY, OrderStatus.SENT_TO_KITCHEN, false, 0, 1, true, true))).doesNotContain(OrderAction.MARK_PICKED_UP);
        assertThat(OrderStateMachine.legal(state(ServiceMode.DELIVERY, OrderStatus.PICKED_UP, false, 0, 1, true, true))).containsExactly(OrderAction.MARK_DELIVERED);
        assertThat(OrderStateMachine.legal(state(ServiceMode.DELIVERY, OrderStatus.DELIVERED, false, 0, 1, true, true))).isEmpty();
    }

    @Test
    void P1_ORD_07_heldOrder_allowsOnlyRecall_withOrderHeld409() {
        var held = state(ServiceMode.DINE_IN, OrderStatus.OPEN, true, 2, 2, false, false);
        assertThat(OrderStateMachine.legal(held)).containsExactly(OrderAction.RECALL);
        assertThatThrownBy(() -> OrderStateMachine.require(OrderAction.ADD_LINE, held)).isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("ORDER_HELD"));
    }

    @Test
    void P1_ORD_09_allowed_removesWhatTheCallerHasNoPermissionFor() {
        var s = state(ServiceMode.DINE_IN, OrderStatus.OPEN, false, 2, 2, false, false);
        Set<OrderAction> receptionLike = OrderStateMachine.allowed(s, p -> p.equals("ORDER_CREATE"));
        assertThat(receptionLike).contains(OrderAction.SEND_TO_KITCHEN, OrderAction.ADD_LINE)
                .doesNotContain(OrderAction.MOVE_TABLE, OrderAction.MERGE, OrderAction.SPLIT);
        assertThat(OrderStateMachine.allowed(s, p -> false)).isEmpty();
    }
}
