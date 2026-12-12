package com.santhula.rms.orders.service;

import java.util.List;
import java.util.UUID;

/**
 * Spring application event published (after commit listeners may use it) when lines of an order were sent to the
 * kitchen. M1.3 pushes the new KOTs to the kitchen screens from it.
 */
public record OrderSent(UUID orderId, int orderNo, List<UUID> kotIds) {
}
