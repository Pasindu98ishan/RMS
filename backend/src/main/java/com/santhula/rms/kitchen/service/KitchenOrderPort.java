package com.santhula.rms.kitchen.service;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What the kitchen needs to know about orders. The kitchen module does not depend on the orders module (orders
 * already depends on the kitchen); the orders module implements this port. Read inside the caller's transaction.
 */
public interface KitchenOrderPort {

    /** The order facts a kitchen ticket shows. Ordering point and customer are read now, not stored on the KOT. */
    record OrderBrief(UUID orderId, int orderNo, String orderType, String serviceMode, String tableNumber, String customerName,
                      String tokenNo, String orderingPointName, String status) {
    }

    /** An order line as the kitchen sees it. */
    record LineBrief(UUID lineId, String name, List<String> modifierNames, String note) {
    }

    Map<UUID, OrderBrief> orders(Collection<UUID> orderIds);

    Map<UUID, LineBrief> lines(Collection<UUID> lineIds);
}
