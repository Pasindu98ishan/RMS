package com.santhula.rms.orders.service;

import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.TableStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * ORDER_CHANGED and TABLE_STATUS_CHANGED on {@code /topic/pos.orders} (components/events.yaml). Sent only after the
 * transaction commits, so a client that reloads on the event sees the change. Hints only: clients reload over REST.
 */
@Component
public class OrderEventPublisher {

    public static final String TOPIC = "/topic/pos.orders";
    private static final Logger log = LoggerFactory.getLogger(OrderEventPublisher.class);

    private final SimpMessagingTemplate broker;
    private final Clock clock;

    public OrderEventPublisher(SimpMessagingTemplate broker, Clock clock) {
        this.broker = broker;
        this.clock = clock;
    }

    /** The order as it is now (call after the change is flushed, so the version is the new one). */
    public void orderChanged(CustomerOrder order) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", order.getId());
        data.put("orderNo", order.getOrderNo());
        data.put("status", order.getStatus().name());
        data.put("orderType", order.getOrderType().name());
        if (order.getDineIn() != null) {
            data.put("tableId", order.getDineIn().getTableId());
        }
        data.put("held", order.isHeld());
        data.put("version", order.getVersion());
        afterCommit("ORDER_CHANGED", data);
    }

    /** Every station's KOT is READY (P1-KDS-03): the POS alerts with a sound and lists the order under Ready. */
    public void orderReady(CustomerOrder order, String tableNumber, String customerName) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", order.getId());
        data.put("orderNo", order.getOrderNo());
        data.put("orderType", order.getOrderType().name());
        if (tableNumber != null) {
            data.put("tableNumber", tableNumber);
        }
        if (customerName != null) {
            data.put("customerName", customerName);
        }
        if (order.getTakeaway() != null && order.getTakeaway().getTokenNo() != null) {
            data.put("tokenNo", order.getTakeaway().getTokenNo());
        }
        afterCommit("ORDER_READY", data);
    }

    public void tableStatusChanged(UUID tableId, TableStatus status, UUID orderId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tableId", tableId);
        data.put("status", status.name());
        if (orderId != null) {
            data.put("orderId", orderId);
        }
        afterCommit("TABLE_STATUS_CHANGED", data);
    }

    private void afterCommit(String event, Map<String, Object> data) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("event", event);
        envelope.put("id", UUID.randomUUID());
        envelope.put("at", Instant.now(clock).toString());
        envelope.put("data", data);
        Runnable send = () -> {
            try {
                broker.convertAndSend(TOPIC, envelope);
            } catch (RuntimeException e) {
                log.warn("Could not publish {} on {}: {}", event, TOPIC, e.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
    }
}
