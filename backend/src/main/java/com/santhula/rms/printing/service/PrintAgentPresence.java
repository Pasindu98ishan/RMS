package com.santhula.rms.printing.service;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;
import org.springframework.web.socket.messaging.SessionUnsubscribeEvent;

/**
 * Which terminals have a print agent connected right now (ADR-009 section 6): a STOMP session that holds the
 * {@code /topic/print.{terminalId}} subscription. Only the agent of that terminal can subscribe there (the STOMP
 * interceptor checks its device token). When an agent subscribes, its waiting jobs are pushed again shortly after, once
 * the broker has registered the subscription.
 */
@Component
public class PrintAgentPresence {

    private static final Pattern PRINT = Pattern.compile("^/topic/print\\.([0-9a-fA-F-]{36})$");
    private static final Logger log = LoggerFactory.getLogger(PrintAgentPresence.class);

    /** STOMP session id -> terminal id. */
    private final Map<String, UUID> sessions = new ConcurrentHashMap<>();
    private final ObjectProvider<PrintQueueService> queue;

    public PrintAgentPresence(ObjectProvider<PrintQueueService> queue) {
        this.queue = queue;
    }

    public boolean connected(UUID terminalId) {
        return sessions.containsValue(terminalId);
    }

    /** Also used by tests, which have no WebSocket. */
    public void connect(String sessionId, UUID terminalId) {
        sessions.put(sessionId, terminalId);
    }

    public void disconnect(String sessionId) {
        sessions.remove(sessionId);
    }

    @EventListener
    public void onSubscribe(SessionSubscribeEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        Matcher m = PRINT.matcher(accessor.getDestination() == null ? "" : accessor.getDestination());
        if (!m.matches() || accessor.getSessionId() == null) {
            return;
        }
        UUID terminalId = UUID.fromString(m.group(1));
        connect(accessor.getSessionId(), terminalId);
        log.info("Print agent of terminal {} connected", terminalId);
        CompletableFuture.runAsync(() -> {
            try {
                queue.getObject().deliverPending(terminalId);
            } catch (RuntimeException e) {
                log.warn("Could not re-send the waiting print jobs of terminal {}: {}", terminalId, e.getMessage());
            }
        }, CompletableFuture.delayedExecutor(500, TimeUnit.MILLISECONDS));
    }

    @EventListener
    public void onUnsubscribe(SessionUnsubscribeEvent event) {
        String sessionId = StompHeaderAccessor.wrap(event.getMessage()).getSessionId();
        if (sessionId != null) {
            disconnect(sessionId);
        }
    }

    @EventListener
    public void onDisconnect(SessionDisconnectEvent event) {
        UUID terminalId = sessions.remove(event.getSessionId());
        if (terminalId != null) {
            log.info("Print agent of terminal {} disconnected", terminalId);
        }
    }
}
