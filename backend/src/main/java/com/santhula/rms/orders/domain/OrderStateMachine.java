package com.santhula.rms.orders.domain;

import static com.santhula.rms.orders.domain.OrderStatus.ASSIGNED;
import static com.santhula.rms.orders.domain.OrderStatus.OPEN;
import static com.santhula.rms.orders.domain.OrderStatus.PICKED_UP;
import static com.santhula.rms.orders.domain.OrderStatus.PREPARING;
import static com.santhula.rms.orders.domain.OrderStatus.READY;
import static com.santhula.rms.orders.domain.OrderStatus.SENT_TO_KITCHEN;
import static com.santhula.rms.orders.domain.OrderStatus.SERVED;

import com.santhula.rms.common.error.ApiException;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The order state machines of M1.2 in one place (m1.2-scope.md §4, P1-ORD-09). {@link #legal} says which actions
 * the order's state allows; {@link #allowed} also applies the caller's permissions and is what the API returns as
 * {@code allowedActions}; {@link #require} guards an operation with 409 ILLEGAL_STATUS_TRANSITION.
 */
public final class OrderStateMachine {

    /** The state the rules look at. {@code pendingLines}: lines not sent yet; {@code activeLines}: not cancelled. */
    public record State(ServiceMode mode, OrderStatus status, boolean held, int pendingLines, int activeLines,
                        boolean anySent, boolean hasRider) {

        public static State of(CustomerOrder order, int pendingLines, int activeLines, boolean anySent) {
            boolean rider = order.getDelivery() != null && order.getDelivery().getRiderId() != null;
            return new State(order.mode(), order.getStatus(), order.isHeld(), pendingLines, activeLines, anySent, rider);
        }
    }

    /** Statuses in which the order can still be edited (lines, header, price list, table), per service mode. */
    private static final Map<ServiceMode, Set<OrderStatus>> EDITABLE = Map.of(
            ServiceMode.DINE_IN, EnumSet.of(OPEN, SENT_TO_KITCHEN, PREPARING, READY, SERVED),
            ServiceMode.TAKEAWAY, EnumSet.of(OPEN),                     // later statuses come with payment (M1.4)
            ServiceMode.DELIVERY, EnumSet.of(OPEN, SENT_TO_KITCHEN, PREPARING));

    private OrderStateMachine() {
    }

    /** Actions the order's state allows, whoever asks. */
    public static Set<OrderAction> legal(State s) {
        Set<OrderAction> actions = EnumSet.noneOf(OrderAction.class);
        if (s.held()) {
            actions.add(OrderAction.RECALL);   // a held order is parked: recall it first (§3.13)
            return actions;
        }
        boolean editable = EDITABLE.get(s.mode()).contains(s.status());
        if (editable) {
            actions.add(OrderAction.UPDATE_ORDER);
            actions.add(OrderAction.ADD_LINE);
            actions.add(OrderAction.CHANGE_PRICE_LIST);
            if (s.pendingLines() > 0) {
                actions.add(OrderAction.EDIT_LINES);
                if (s.mode() != ServiceMode.TAKEAWAY) {   // takeaway goes to the kitchen when paid (§3.6)
                    actions.add(OrderAction.SEND_TO_KITCHEN);
                }
            }
        }
        if (s.status() == OPEN && !s.anySent()) {
            actions.add(OrderAction.HOLD);
        }
        if (s.mode() == ServiceMode.DINE_IN) {
            if (EnumSet.of(SENT_TO_KITCHEN, PREPARING, READY).contains(s.status())) {
                actions.add(OrderAction.MARK_SERVED);
            }
            if (editable) {
                actions.add(OrderAction.MOVE_TABLE);
                actions.add(OrderAction.MERGE);
                if (s.activeLines() >= 2) {               // at least one line must stay behind
                    actions.add(OrderAction.SPLIT);
                }
            }
        }
        if (s.mode() == ServiceMode.DELIVERY) {
            if (EnumSet.of(SENT_TO_KITCHEN, PREPARING, READY, ASSIGNED).contains(s.status())) {
                actions.add(OrderAction.ASSIGN_RIDER);   // riders are often chosen while the food cooks (§3.7)
            }
            if (EnumSet.of(READY, ASSIGNED).contains(s.status()) && s.hasRider()) {
                actions.add(OrderAction.MARK_PICKED_UP);
            }
            if (s.status() == PICKED_UP) {
                actions.add(OrderAction.MARK_DELIVERED);
            }
        }
        return actions;
    }

    /** {@link #legal} actions the caller also has the permission for: the order's {@code allowedActions}. */
    public static Set<OrderAction> allowed(State s, Predicate<String> hasPermission) {
        Set<OrderAction> actions = legal(s);
        actions.removeIf(a -> !hasPermission.test(a.permission()));
        return actions;
    }

    /** 409 ILLEGAL_STATUS_TRANSITION with a plain-English reason when the state does not allow the action. */
    public static void require(OrderAction action, State s) {
        if (legal(s).contains(action)) {
            return;
        }
        if (s.held()) {
            throw ApiException.conflict("ORDER_HELD", "Order on hold", "This order is on hold. Recall it first.");
        }
        String detail;
        if (action == OrderAction.SEND_TO_KITCHEN && s.mode() == ServiceMode.TAKEAWAY) {
            detail = "Takeaway orders are sent to the kitchen only after payment.";
        } else {
            detail = "This order cannot " + action.phrase() + " while it is " + s.status().name().replace('_', ' ').toLowerCase() + ".";
        }
        throw ApiException.conflict("ILLEGAL_STATUS_TRANSITION", "Not allowed now", detail);
    }
}
