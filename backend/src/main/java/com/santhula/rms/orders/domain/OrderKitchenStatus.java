package com.santhula.rms.orders.domain;

import java.util.List;

/**
 * How the kitchen moves an order on (m1.3-scope.md section 1 "Order status from the kitchen", P1-ORD-09). A pure
 * function of the order's mode, its status and the statuses of its KOTs, so every case is unit tested.
 *
 * <ul>
 *   <li>Takeaway and delivery (also credit with that mode): while the order is SENT_TO_KITCHEN, PREPARING or READY, it is
 *       PREPARING once any KOT is past NEW and READY once every non-cancelled KOT is READY or HANDED_OVER. A delivery
 *       order that already has a rider goes straight to ASSIGNED when it turns READY (M1.2 section 3.7).</li>
 *   <li>Dine-in keeps SENT_TO_KITCHEN while cooking ("ready" is the event and the {@code kitchenReady} flag); when every
 *       non-cancelled KOT is HANDED_OVER it becomes SERVED. Undoing a HANDED_OVER step puts it back.</li>
 *   <li>A cancelled KOT never holds an order back. Statuses after these (ASSIGNED, PICKED_UP, SERVED set by hand...) are
 *       left alone.</li>
 *   <li>Counter lines (CR-3) make no KOT and never count. An order of which nothing goes to a kitchen is SERVED at send
 *       (dine-in) or READY / ASSIGNED (takeaway, delivery): {@link #afterSend}.</li>
 * </ul>
 */
public final class OrderKitchenStatus {

    private static final String NEW = "NEW";
    private static final String READY = "READY";
    private static final String HANDED_OVER = "HANDED_OVER";
    private static final String CANCELLED = "CANCELLED";

    private OrderKitchenStatus() {
    }

    /**
     * @param kots        KotStatus names of every KOT of the order (cancelled ones included)
     * @param changedFrom the KOT status that just changed (null when unknown), with {@code undo} whether it was reverted
     */
    public static OrderStatus target(ServiceMode mode, OrderStatus current, boolean hasRider, List<String> kots, String changedFrom, boolean undo) {
        List<String> active = kots.stream().filter(s -> !CANCELLED.equals(s)).toList();
        if (active.isEmpty()) {
            return current;
        }
        boolean allHandedOver = active.stream().allMatch(HANDED_OVER::equals);
        if (mode == ServiceMode.DINE_IN) {
            if (current == OrderStatus.SENT_TO_KITCHEN && allHandedOver) {
                return OrderStatus.SERVED;
            }
            if (current == OrderStatus.SERVED && undo && HANDED_OVER.equals(changedFrom) && !allHandedOver) {
                return OrderStatus.SENT_TO_KITCHEN;
            }
            return current;
        }
        if (current != OrderStatus.SENT_TO_KITCHEN && current != OrderStatus.PREPARING && current != OrderStatus.READY) {
            return current;
        }
        boolean allDone = active.stream().allMatch(s -> READY.equals(s) || HANDED_OVER.equals(s));
        boolean anyStarted = active.stream().anyMatch(s -> !NEW.equals(s));
        if (allDone) {
            return mode == ServiceMode.DELIVERY && hasRider ? OrderStatus.ASSIGNED : OrderStatus.READY;
        }
        return anyStarted ? OrderStatus.PREPARING : OrderStatus.SENT_TO_KITCHEN;
    }

    /**
     * The status right after sendOrderToKitchen.
     *
     * @param madeKots whether this send made at least one KOT (it had kitchen lines)
     * @param kots     KotStatus names of every KOT of the order after the send (cancelled ones included)
     */
    public static OrderStatus afterSend(ServiceMode mode, OrderStatus current, boolean hasRider, boolean madeKots, List<String> kots) {
        if (current != OrderStatus.OPEN && current != OrderStatus.SERVED) {
            return current;   // a takeaway / delivery already cooking or ready stays as it is
        }
        if (madeKots) {
            return OrderStatus.SENT_TO_KITCHEN;   // more items put a served dine-in order back in the kitchen
        }
        if (current == OrderStatus.SERVED) {
            return current;   // only counter items added to a served order
        }
        if (kots.stream().allMatch(CANCELLED::equals)) {
            // nothing of the order goes to a kitchen: the cashier hands it over
            if (mode == ServiceMode.DINE_IN) {
                return OrderStatus.SERVED;
            }
            return mode == ServiceMode.DELIVERY && hasRider ? OrderStatus.ASSIGNED : OrderStatus.READY;
        }
        return target(mode, OrderStatus.SENT_TO_KITCHEN, hasRider, kots, null, false);
    }

    /**
     * {@code kitchenReady} of an order (P1-KDS-03, CR-3): its KOTs are {@link #ready}, or it is a takeaway / delivery
     * order, not final, whose sent lines are all counter lines (it has sent counter lines and no live KOT). A dine-in
     * counter-only order is SERVED at send, so it is not "ready" any more, like a dine-in order whose KOTs were handed over.
     */
    public static boolean kitchenReady(ServiceMode mode, OrderStatus status, boolean sentCounterLines, List<String> kots) {
        return ready(kots) || counterOnlyReady(mode, status, sentCounterLines, kots);
    }

    public static boolean counterOnlyReady(ServiceMode mode, OrderStatus status, boolean sentCounterLines, List<String> kots) {
        return mode != ServiceMode.DINE_IN && !status.isFinal() && sentCounterLines && kots.stream().allMatch(CANCELLED::equals);
    }

    /** True when {@code kots} has a READY KOT and none still NEW or PREPARING: the order can be handed over now. */
    public static boolean ready(List<String> kots) {
        boolean anyReady = kots.stream().anyMatch(READY::equals);
        boolean working = kots.stream().anyMatch(s -> NEW.equals(s) || "PREPARING".equals(s));
        return anyReady && !working;
    }
}
