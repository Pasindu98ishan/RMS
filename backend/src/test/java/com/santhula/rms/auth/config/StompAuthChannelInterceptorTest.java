package com.santhula.rms.auth.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.santhula.rms.common.security.TokenClaims;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/**
 * STOMP security (P1-DIN-04, m1.2 Q50): CONNECT needs a valid access token, SUBSCRIBE to /topic/pos.orders needs
 * ORDER_VIEW and a terminal session. A refused SUBSCRIBE is an ERROR frame (the exception), not silence.
 */
class StompAuthChannelInterceptorTest {

    private final JwtDecoder decoder = mock(JwtDecoder.class);
    private final com.santhula.rms.auth.service.TerminalService terminals = mock(com.santhula.rms.auth.service.TerminalService.class);
    private final StompAuthChannelInterceptor interceptor = new StompAuthChannelInterceptor(decoder, terminals);
    private final MessageChannel channel = mock(MessageChannel.class);

    private Jwt jwt(boolean terminal, String... permissions) {
        Jwt.Builder b = Jwt.withTokenValue("t").header("alg", "HS256").subject(UUID.randomUUID().toString())
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).claim(TokenClaims.PERMISSIONS, List.of(permissions));
        if (terminal) {
            b.claim(TokenClaims.TERMINAL_ID, UUID.randomUUID().toString());
        }
        return b.build();
    }

    private Message<?> connect(String authorization) {
        StompHeaderAccessor a = StompHeaderAccessor.create(StompCommand.CONNECT);
        if (authorization != null) {
            a.addNativeHeader("Authorization", authorization);
        }
        a.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], a.getMessageHeaders());
    }

    /** CONNECT with a token, then SUBSCRIBE as the user it created. */
    private Message<?> subscribeAs(Jwt token, String destination) {
        when(decoder.decode("good")).thenReturn(token);
        Message<?> connectMessage = connect("Bearer good");
        StompHeaderAccessor connectAccessor = org.springframework.messaging.support.MessageHeaderAccessor.getAccessor(connectMessage, StompHeaderAccessor.class);
        interceptor.preSend(connectMessage, channel);
        StompHeaderAccessor sub = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        sub.setDestination(destination);
        sub.setUser(connectAccessor.getUser());
        sub.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], sub.getMessageHeaders());
    }

    @Test
    void P1_DIN_04_connect_withoutAToken_orWithABadOne_isRefused() {
        assertThatThrownBy(() -> interceptor.preSend(connect(null), channel)).isInstanceOf(MessageDeliveryException.class);
        when(decoder.decode("bad")).thenThrow(new JwtException("expired"));
        assertThatThrownBy(() -> interceptor.preSend(connect("Bearer bad"), channel)).isInstanceOf(MessageDeliveryException.class);
    }

    @Test
    void P1_DIN_04_posTerminalWithOrderView_mayFollowPosOrders() {
        Message<?> sub = subscribeAs(jwt(true, "ORDER_VIEW"), "/topic/pos.orders");
        assertThat(interceptor.preSend(sub, channel)).isSameAs(sub);
    }

    @Test
    void Q50_kitchenTerminal_subscribingToPosOrders_isRefusedWithAnErrorFrame() {
        Message<?> sub = subscribeAs(jwt(true, "KDS_OPERATE"), "/topic/pos.orders");
        assertThatThrownBy(() -> interceptor.preSend(sub, channel)).isInstanceOf(MessageDeliveryException.class)
                .hasMessageContaining("/topic/pos.orders");
    }

    @Test
    void ADR008_personalSession_cannotFollowPosOrders_andUnknownTopicsAreRefused() {
        Message<?> personal = subscribeAs(jwt(false, "ORDER_VIEW"), "/topic/pos.orders");
        assertThatThrownBy(() -> interceptor.preSend(personal, channel)).isInstanceOf(MessageDeliveryException.class);
        Message<?> unknown = subscribeAs(jwt(true, "ORDER_VIEW"), "/topic/kitchen.1");
        assertThatThrownBy(() -> interceptor.preSend(unknown, channel)).isInstanceOf(MessageDeliveryException.class);
        Message<?> own = subscribeAs(jwt(true), "/user/queue/notifications");
        assertThat(interceptor.preSend(own, channel)).isSameAs(own);
    }

    // ------------------------------------------------------------------ M1.3: kitchen stations, print agents

    private static final UUID STATION_1 = UUID.randomUUID();
    private static final UUID STATION_2 = UUID.randomUUID();

    private Jwt kitchenJwt(UUID terminalId, String... permissions) {
        return Jwt.withTokenValue("t").header("alg", "HS256").subject(UUID.randomUUID().toString())
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).claim(TokenClaims.PERMISSIONS, List.of(permissions))
                .claim(TokenClaims.TERMINAL_ID, terminalId.toString()).build();
    }

    private void kitchenTerminal(UUID terminalId, UUID station) {
        when(terminals.info(terminalId)).thenReturn(java.util.Optional.of(new com.santhula.rms.auth.service.TerminalService.TerminalInfo(
                terminalId, "KDS", com.santhula.rms.common.domain.TerminalType.KITCHEN, null, station, true)));
    }

    @Test
    void P1_KDS_decision2_kitchenScreen_subscribesOnlyToItsOwnStation_viewAllToAny() {
        UUID kds = UUID.randomUUID();
        kitchenTerminal(kds, STATION_1);
        Message<?> own = subscribeAs(kitchenJwt(kds, "KDS_OPERATE"), "/topic/kitchen." + STATION_1);
        assertThat(interceptor.preSend(own, channel)).isSameAs(own);
        Message<?> other = subscribeAs(kitchenJwt(kds, "KDS_OPERATE"), "/topic/kitchen." + STATION_2);
        assertThatThrownBy(() -> interceptor.preSend(other, channel)).isInstanceOf(MessageDeliveryException.class);
        Message<?> viewAll = subscribeAs(kitchenJwt(UUID.randomUUID(), "KDS_VIEW_ALL"), "/topic/kitchen." + STATION_2);
        assertThat(interceptor.preSend(viewAll, channel)).isSameAs(viewAll);
        Message<?> alerts = subscribeAs(kitchenJwt(UUID.randomUUID(), "ORDER_VIEW"), "/topic/pos.alerts");
        assertThat(interceptor.preSend(alerts, channel)).isSameAs(alerts);
        Message<?> noPermission = subscribeAs(kitchenJwt(UUID.randomUUID(), "ORDER_VIEW"), "/topic/kitchen." + STATION_1);
        assertThatThrownBy(() -> interceptor.preSend(noPermission, channel)).isInstanceOf(MessageDeliveryException.class);
    }

    private Message<?> agentConnect(UUID terminalId, String token) {
        StompHeaderAccessor a = StompHeaderAccessor.create(StompCommand.CONNECT);
        a.addNativeHeader("X-Terminal-Id", terminalId.toString());
        a.addNativeHeader("X-Device-Token", token);
        a.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], a.getMessageHeaders());
    }

    @Test
    void ADR009_printAgent_connectsWithItsDeviceToken_subscribesOnlyToItsOwnQueue_andMayNotSend() {
        UUID pos = UUID.randomUUID();
        when(terminals.verifyDeviceToken(pos, "good-token")).thenReturn(java.util.Optional.of(new com.santhula.rms.auth.service.TerminalService.TerminalInfo(
                pos, "POS", com.santhula.rms.common.domain.TerminalType.CASHIER_POS, null, null, true)));
        when(terminals.verifyDeviceToken(pos, "bad")).thenReturn(java.util.Optional.empty());
        assertThatThrownBy(() -> interceptor.preSend(agentConnect(pos, "bad"), channel)).isInstanceOf(MessageDeliveryException.class);

        Message<?> connect = agentConnect(pos, "good-token");
        StompHeaderAccessor acc = org.springframework.messaging.support.MessageHeaderAccessor.getAccessor(connect, StompHeaderAccessor.class);
        interceptor.preSend(connect, channel);
        assertThat(acc.getUser()).isInstanceOf(StompAuthChannelInterceptor.AgentAuthentication.class);

        Message<?> own = subscribe(acc, "/topic/print." + pos);
        assertThat(interceptor.preSend(own, channel)).isSameAs(own);
        Message<?> other = subscribe(acc, "/topic/print." + UUID.randomUUID());
        assertThatThrownBy(() -> interceptor.preSend(other, channel)).isInstanceOf(MessageDeliveryException.class);
        Message<?> orders = subscribe(acc, "/topic/pos.orders");
        assertThatThrownBy(() -> interceptor.preSend(orders, channel)).isInstanceOf(MessageDeliveryException.class);
        StompHeaderAccessor send = StompHeaderAccessor.create(StompCommand.SEND);
        send.setDestination("/app/x");
        send.setUser(acc.getUser());
        send.setLeaveMutable(true);
        Message<?> sendMessage = MessageBuilder.createMessage(new byte[0], send.getMessageHeaders());
        assertThatThrownBy(() -> interceptor.preSend(sendMessage, channel)).isInstanceOf(MessageDeliveryException.class);

        // a user token may not subscribe to a print queue
        Message<?> user = subscribeAs(kitchenJwt(pos, "ORDER_VIEW", "TERMINAL_MANAGE"), "/topic/print." + pos);
        assertThatThrownBy(() -> interceptor.preSend(user, channel)).isInstanceOf(MessageDeliveryException.class);
    }

    private static Message<?> subscribe(StompHeaderAccessor connected, String destination) {
        StompHeaderAccessor sub = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        sub.setDestination(destination);
        sub.setUser(connected.getUser());
        sub.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], sub.getMessageHeaders());
    }
}
