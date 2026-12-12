package com.santhula.rms.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.awaitility.Awaitility;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.support.ExecutorSubscribableChannel;

/**
 * Collects what the server sends to the STOMP broker (the destination and the event envelope), so integration tests can
 * check events without a WebSocket client. Close it after the test.
 */
public final class BrokerMessages implements AutoCloseable {

    /** One message: destination, event name and data. */
    public record Sent(String destination, String event, JsonNode data) {
    }

    private final ExecutorSubscribableChannel channel;
    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    private final MessageHandler handler;
    private static final ObjectMapper JSON = new ObjectMapper();

    public BrokerMessages(ExecutorSubscribableChannel brokerChannel) {
        this.channel = brokerChannel;
        this.handler = m -> {
            Object destination = m.getHeaders().get("simpDestination");
            if (m.getPayload() instanceof byte[] bytes && destination != null) {
                try {
                    JsonNode envelope = JSON.readTree(new String(bytes, StandardCharsets.UTF_8));
                    sent.add(new Sent(destination.toString(), envelope.path("event").asText(), envelope.path("data")));
                } catch (Exception e) {
                    // not an event envelope
                }
            }
        };
        channel.subscribe(handler);
    }

    public List<Sent> all() {
        return List.copyOf(sent);
    }

    public List<Sent> events(String destination, String event) {
        return sent.stream().filter(s -> s.destination().equals(destination) && s.event().equals(event)).toList();
    }

    /** Waits up to 5 s for at least {@code count} such events (delivery is asynchronous). */
    public List<Sent> await(String destination, String event, int count) {
        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> events(destination, event).size() >= count);
        return events(destination, event);
    }

    /** Lets in-flight messages arrive, then returns how many such events there are. */
    public int countAfterSettling(String destination, String event) throws InterruptedException {
        Thread.sleep(300);
        return events(destination, event).size();
    }

    public void clear() {
        sent.clear();
    }

    @Override
    public void close() {
        channel.unsubscribe(handler);
    }
}
