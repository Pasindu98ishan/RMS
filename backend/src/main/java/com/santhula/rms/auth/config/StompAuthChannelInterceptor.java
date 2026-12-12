package com.santhula.rms.auth.config;

import com.santhula.rms.auth.service.TerminalService;
import com.santhula.rms.common.domain.TerminalType;
import com.santhula.rms.common.security.TokenClaims;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.convert.converter.Converter;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;

/**
 * STOMP security (openapi.yaml x-websocket-events). Two kinds of session:
 * <ul>
 *   <li><b>A user</b> sends {@code Authorization: Bearer <accessToken>} on CONNECT. SUBSCRIBE is authorised per
 *       destination: {@code /topic/pos.orders} and {@code /topic/pos.alerts} need ORDER_VIEW and a terminal session (the
 *       POS); {@code /topic/kitchen.{stationId}} needs KDS_VIEW_ALL (any station) or KDS_OPERATE on the KITCHEN terminal
 *       bound to that station; {@code /user/queue/**} any logged-in user.</li>
 *   <li><b>A print agent</b> (ADR-009) sends {@code X-Terminal-Id} and {@code X-Device-Token} on CONNECT, may subscribe
 *       only to {@code /topic/print.{its own terminal id}} and may not send.</li>
 * </ul>
 * A refusal is an exception, which the broker turns into a STOMP ERROR frame. Events are hints only (clients reload over
 * REST), so no business data goes to an unauthorised client.
 */
@Component
public class StompAuthChannelInterceptor implements ChannelInterceptor {

    private static final List<String> POS_TOPICS = List.of("/topic/pos.orders", "/topic/pos.alerts");
    private static final Pattern KITCHEN = Pattern.compile("^/topic/kitchen\\.([0-9a-fA-F-]{36})$");
    private static final Pattern PRINT = Pattern.compile("^/topic/print\\.([0-9a-fA-F-]{36})$");

    /** The identity of a print agent: the terminal it runs for, no user and no permissions. */
    public static final class AgentAuthentication extends AbstractAuthenticationToken {

        private final UUID terminalId;

        AgentAuthentication(UUID terminalId) {
            super(List.of());
            this.terminalId = terminalId;
            setAuthenticated(true);
        }

        @Override
        public Object getCredentials() {
            return "";
        }

        @Override
        public Object getPrincipal() {
            return terminalId;
        }

        public UUID terminalId() {
            return terminalId;
        }
    }

    private final JwtDecoder decoder;
    private final TerminalService terminals;
    private final Converter<Jwt, AbstractAuthenticationToken> converter = SecurityConfig.jwtAuthenticationConverter();

    public StompAuthChannelInterceptor(JwtDecoder decoder, TerminalService terminals) {
        this.decoder = decoder;
        this.terminals = terminals;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }
        if (accessor.getCommand() == StompCommand.CONNECT) {
            accessor.setUser(connect(accessor));
            return message;
        }
        if (accessor.getCommand() == StompCommand.SUBSCRIBE) {
            if (!(accessor.getUser() instanceof Authentication auth)) {
                throw new MessageDeliveryException("Log in first");
            }
            subscribe(auth, accessor.getDestination() == null ? "" : accessor.getDestination());
        } else if (accessor.getCommand() == StompCommand.SEND && accessor.getUser() instanceof AgentAuthentication) {
            throw new MessageDeliveryException("A print agent may only listen");
        }
        return message;
    }

    private Authentication connect(StompHeaderAccessor accessor) {
        String header = accessor.getFirstNativeHeader("Authorization");
        if (header != null) {
            if (!header.startsWith("Bearer ")) {
                throw new MessageDeliveryException("Send Authorization: Bearer <accessToken> on CONNECT");
            }
            try {
                return converter.convert(decoder.decode(header.substring(7).trim()));
            } catch (JwtException e) {
                throw new MessageDeliveryException("Your session has ended. Please log in again.");
            }
        }
        String terminalId = accessor.getFirstNativeHeader("X-Terminal-Id");
        String token = accessor.getFirstNativeHeader("X-Device-Token");
        if (terminalId != null && token != null) {
            try {
                return terminals.verifyDeviceToken(UUID.fromString(terminalId.trim()), token)
                        .<Authentication>map(t -> new AgentAuthentication(t.id()))
                        .orElseThrow(() -> new MessageDeliveryException("This device is not accepted. Ask the owner to set it up again."));
            } catch (IllegalArgumentException e) {
                throw new MessageDeliveryException("This device is not accepted. Ask the owner to set it up again.");
            }
        }
        throw new MessageDeliveryException("Log in first: send Authorization: Bearer <accessToken> on CONNECT");
    }

    private void subscribe(Authentication auth, String destination) {
        Matcher print = PRINT.matcher(destination);
        if (auth instanceof AgentAuthentication agent) {
            if (print.matches() && agent.terminalId().toString().equalsIgnoreCase(print.group(1))) {
                return;
            }
            throw refused(destination);
        }
        if (destination.startsWith("/user/queue/")) {
            return;
        }
        if (!(auth.getPrincipal() instanceof Jwt jwt) || jwt.getClaimAsString(TokenClaims.TERMINAL_ID) == null) {
            throw new MessageDeliveryException("Use a registered counter device to follow live updates");
        }
        Collection<String> permissions = auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
        if (POS_TOPICS.contains(destination) && permissions.contains("ORDER_VIEW")) {
            return;
        }
        Matcher kitchen = KITCHEN.matcher(destination);
        if (kitchen.matches() && (permissions.contains("KDS_VIEW_ALL") || permissions.contains("KDS_OPERATE"))) {
            if (permissions.contains("KDS_VIEW_ALL")) {
                return;
            }
            UUID station = UUID.fromString(kitchen.group(1));
            boolean own = terminals.info(UUID.fromString(jwt.getClaimAsString(TokenClaims.TERMINAL_ID)))
                    .filter(t -> t.type() == TerminalType.KITCHEN && station.equals(t.kitchenStationId())).isPresent();
            if (own) {
                return;
            }
        }
        throw refused(destination);
    }

    private static MessageDeliveryException refused(String destination) {
        return new MessageDeliveryException("You may not subscribe to " + destination);
    }
}
