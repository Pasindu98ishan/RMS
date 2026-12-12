package com.santhula.rms.common.messaging;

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
 * Sends the standard event envelope {event, id, at, data} (components/events.yaml) to a STOMP destination, after the
 * surrounding transaction commits, so a client that reloads on the message sees the change. Events are hints:
 * clients reload over REST (architecture.md section 4).
 */
@Component
public class StompPublisher {

    private static final Logger log = LoggerFactory.getLogger(StompPublisher.class);

    private final SimpMessagingTemplate broker;
    private final Clock clock;

    public StompPublisher(SimpMessagingTemplate broker, Clock clock) {
        this.broker = broker;
        this.clock = clock;
    }

    /** {@code data} is serialised as it is (maps and records); it is read now, not when the message is sent. */
    public void publish(String destination, String event, Object data) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("event", event);
        envelope.put("id", UUID.randomUUID());
        envelope.put("at", Instant.now(clock).toString());
        envelope.put("data", data);
        Runnable send = () -> {
            try {
                broker.convertAndSend(destination, envelope);
            } catch (RuntimeException e) {
                log.warn("Could not publish {} on {}: {}", event, destination, e.getMessage());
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
