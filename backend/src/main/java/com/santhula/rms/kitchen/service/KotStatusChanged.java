package com.santhula.rms.kitchen.service;

import java.util.UUID;

/**
 * Published (synchronously, inside the step's transaction) when a KOT moved to another status, by a tap or an undo. The
 * orders module listens and moves the order on (takeaway / delivery PREPARING and READY, dine-in SERVED) and raises
 * ORDER_READY. {@code from} and {@code to} are KotStatus names ({@code undo}: the change reverted the previous step).
 */
public record KotStatusChanged(UUID kotId, UUID orderId, UUID stationId, String from, String to, boolean undo) {
}
