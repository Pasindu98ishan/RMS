package com.santhula.rms.orders;

import static com.santhula.rms.support.ProblemMatchers.forbidden;
import static com.santhula.rms.support.ProblemMatchers.problem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhula.rms.auth.domain.SystemRole;
import com.santhula.rms.kitchen.service.StationMonitorService;
import com.santhula.rms.support.BrokerMessages;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Kitchen screens (M1.3): KOT content and station scope, status steps and undo, order status from the kitchen,
 * ORDER_READY, resend, the done list, and the station heartbeat (P1-KOT-01..03, P1-KDS-01..08, P1-ORD-09).
 */
class KitchenIT extends OrderTestSupport {

    @Autowired
    @Qualifier("brokerChannel")
    ExecutorSubscribableChannel brokerChannel;
    @Autowired
    StationMonitorService monitor;

    private BrokerMessages broker;
    /** A Kitchen user on the KITCHEN terminal of each station (index = station 1..3 minus 1). */
    private final List<Session> kds = new ArrayList<>();
    private final List<TerminalKey> kdsTerminals = new ArrayList<>();

    @BeforeEach
    void kitchens() throws Exception {
        broker = new BrokerMessages(brokerChannel);
        for (String stationId : stationIds) {
            TerminalKey key = kitchenTerminal(stationId);
            kdsTerminals.add(key);
            kds.add(login(createUser(owner, SystemRole.KITCHEN, null), PASSWORD, key));
        }
    }

    @AfterEach
    void closeBroker() {
        broker.close();
    }

    private TerminalKey kitchenTerminal(String stationId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("credentials", Map.of("username", OWNER, "password", OWNER_PASSWORD));
        body.put("name", unique("KDS-"));
        body.put("type", "KITCHEN");
        body.put("kitchenStationId", stationId);
        JsonNode res = body(mvc.perform(post(API + "/terminals").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))
                .with(r -> {
                    r.setRemoteAddr(randomIp());
                    return r;
                })).andExpect(status().isCreated()));
        return new TerminalKey(UUID.fromString(res.at("/terminal/id").asText()), res.get("deviceToken").asText());
    }

    private JsonNode threeStationOrder(String table) throws Exception {
        JsonNode order = add(cashier, dineIn(cashier, table(table)), rice, 2);
        order = add(cashier, order, kottu, 1);
        order = add(cashier, order, juice, 1);
        return sent(cashier, order);
    }

    private JsonNode open(Session s) throws Exception {
        return body(doGet(s, "/kots").andExpect(status().isOk()));
    }

    private ResultActions step(Session s, String kotId, String status) throws Exception {
        return doPost(s, "/kots/" + kotId + "/status", Map.of("status", status));
    }

    private JsonNode stepped(Session s, String kotId, String status) throws Exception {
        return body(step(s, kotId, status).andExpect(status().isOk()));
    }

    private ResultActions undo(Session s, String kotId) throws Exception {
        return doPost(s, "/kots/" + kotId + "/undo", null);
    }

    private static String kotOfStation(JsonNode order, String stationId) {
        for (JsonNode k : order.get("kots")) {
            if (k.get("kitchenStationId").asText().equals(stationId)) {
                return k.get("id").asText();
            }
        }
        throw new AssertionError("no KOT for station " + stationId);
    }

    /** Re-login after the clock moved past the access token lifetime. */
    private Session relogin(Session s, TerminalKey terminal) throws Exception {
        return login(s.username(), s.username().equals(OWNER) ? OWNER_PASSWORD : PASSWORD, terminal);
    }

    // ------------------------------------------------------------------ KOT content and station scope

    @Test
    void P1_KOT_01_P1_KOT_02_P1_KOT_03_threeStations_threeKots_eachStationSeesOnlyItsOwn_withTheTicketContent() throws Exception {
        JsonNode order = threeStationOrder("K1");
        assertThat(order.get("kots")).hasSize(3);

        JsonNode k1 = open(kds.get(0));
        assertThat(k1).hasSize(1);
        JsonNode kot = k1.get(0);
        assertThat(kot.get("kotNo").asInt()).isEqualTo(1);
        assertThat(kot.get("orderNo").asInt()).isEqualTo(order.get("orderNo").asInt());
        assertThat(kot.get("orderType").asText()).isEqualTo("DINE_IN");
        assertThat(kot.get("tableNumber").asText()).isEqualTo("K1");
        assertThat(kot.get("orderingPointName").asText()).isEqualTo("Cashier");
        assertThat(kot.get("status").asText()).isEqualTo("NEW");
        assertThat(kot.get("resent").asBoolean()).isFalse();
        assertThat(kot.get("targetPrepMinutes").asInt()).isEqualTo(15);
        assertThat(kot.get("lines")).hasSize(1);
        assertThat(kot.at("/lines/0/name").asText()).isEqualTo("Rice");
        assertThat(kot.at("/lines/0/qty").asInt()).isEqualTo(2);
        assertThat(kot.get("otherKitchens").asBoolean()).isTrue();
        assertThat(kot.get("otherKitchenNames")).hasSize(2);
        assertThat(kot.has("readyAt")).isFalse();
        assertThat(open(kds.get(1)).get(0).at("/lines/0/name").asText()).isEqualTo("Kottu");
        assertThat(open(kds.get(2)).get(0).at("/lines/0/name").asText()).isEqualTo("Juice");

        // P1-KOT-03: each station got its own KOT_CREATED on /topic/kitchen.{stationId}
        for (String stationId : stationIds) {
            assertThat(broker.await("/topic/kitchen." + stationId, "KOT_CREATED", 1).get(0).data().get("orderNo").asInt())
                    .isEqualTo(order.get("orderNo").asInt());
        }

        // A Kitchen 1 screen cannot read Kitchen 2
        String k2Kot = kotOfStation(order, stationIds.get(1));
        doGet(kds.get(0), "/kots?stationId=" + stationIds.get(1)).andExpect(forbidden());
        doGet(kds.get(0), "/kots/" + k2Kot).andExpect(forbidden());
        doGet(kds.get(0), "/kots/done?stationId=" + stationIds.get(1)).andExpect(forbidden());
        // ...a user holding KDS_VIEW_ALL (the cashier) reads every station, or one
        assertThat(open(cashier)).hasSize(3);
        assertThat(body(doGet(cashier, "/kots?stationId=" + stationIds.get(1)))).hasSize(1);
        doGet(cashier, "/kots/" + k2Kot).andExpect(status().isOk()).andExpect(jsonPath("$.kitchenStationName").value("Kitchen 2"));
        // a single-station order has no "other kitchens" note
        JsonNode single = sent(cashier, add(cashier, dineIn(cashier, table("K2")), rice, 1));
        doGet(kds.get(0), "/kots/" + kotOfStation(single, stationIds.get(0))).andExpect(jsonPath("$.otherKitchens").value(false));
        // the order screen shows the KOTs with their status
        assertThat(reload(cashier, order).at("/kots/0/status").asText()).isEqualTo("NEW");
    }

    // ------------------------------------------------------------------ steps and undo

    @Test
    void P1_KDS_02_P1_KDS_08_stepsForwardOnly_doubleTap_illegalJump_undoWithin10s_prepTimeRecorded() throws Exception {
        JsonNode order = threeStationOrder("K3");
        String kot = kotOfStation(order, stationIds.get(0));
        Session k1 = kds.get(0);

        JsonNode prep = stepped(k1, kot, "PREPARING");
        assertThat(prep.get("status").asText()).isEqualTo("PREPARING");
        assertThat(prep.has("preparingAt")).isTrue();
        assertThat(prep.has("undoUntil")).isTrue();
        assertThat(stepped(k1, kot, "PREPARING").get("version").asInt()).isEqualTo(prep.get("version").asInt());   // double tap
        step(k1, kot, "HANDED_OVER").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        doPost(k1, "/kots/" + kot + "/status", Map.of("status", "NEW")).andExpect(status().is4xxClientError());

        clock.advance(Duration.ofSeconds(9));
        JsonNode undone = body(undo(k1, kot).andExpect(status().isOk()));
        assertThat(undone.get("status").asText()).isEqualTo("NEW");
        assertThat(undone.has("preparingAt")).isFalse();
        undo(k1, kot).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));   // nothing to undo on NEW

        stepped(k1, kot, "PREPARING");
        clock.advance(Duration.ofSeconds(120));
        k1 = relogin(k1, kdsTerminals.get(0));
        JsonNode ready = stepped(k1, kot, "READY");
        assertThat(ready.get("prepSeconds").asInt()).isGreaterThanOrEqualTo(120);   // P1-KDS-08: readyAt - sentAt
        clock.advance(Duration.ofSeconds(11));
        undo(k1, kot).andExpect(problem(409, "UNDO_EXPIRED"));
        assertThat(body(doGet(k1, "/kots/" + kot)).has("undoUntil")).isFalse();
        assertThat(broker.await("/topic/kitchen." + stationIds.get(0), "KOT_UPDATED", 3)).isNotEmpty();
        assertThat(broker.await("/topic/pos.orders", "KOT_STATUS_CHANGED", 3)).isNotEmpty();
    }

    @Test
    void decision13_onlyTheKotsOwnKitchenTerminalSteps_ownerAndManagerToo_posTerminalIs403() throws Exception {
        JsonNode order = threeStationOrder("K4");
        String kot = kotOfStation(order, stationIds.get(0));
        step(owner, kot, "PREPARING").andExpect(forbidden());                 // Owner on an ADMIN terminal
        step(asRole(SystemRole.MANAGER), kot, "PREPARING").andExpect(forbidden());   // Manager on a POS terminal
        step(cashier, kot, "PREPARING").andExpect(forbidden());               // no KDS_OPERATE
        step(kds.get(1), kot, "PREPARING").andExpect(forbidden());            // Kitchen 2 screen
        // Owner and Manager may log in on the station's KITCHEN terminal and step from there
        Session ownerAtKds = login(OWNER, OWNER_PASSWORD, kdsTerminals.get(0));
        stepped(ownerAtKds, kot, "PREPARING");
        Session managerAtKds = login(createUser(owner, SystemRole.MANAGER, null), PASSWORD, kdsTerminals.get(0));
        stepped(managerAtKds, kot, "READY");
        undo(kds.get(1), kot).andExpect(forbidden());
        // reading: Owner and Manager on a KITCHEN terminal see its own station by default, a POS user every station
        assertThat(open(ownerAtKds)).allSatisfy(k -> assertThat(k.get("kitchenStationId").asText()).isEqualTo(stationIds.get(0)));
    }

    // ------------------------------------------------------------------ order status from the kitchen, ORDER_READY

    @Test
    void P1_KDS_03_orderReady_firesOnlyAfterTheLastStation_kitchenReady_thenDineInServedAfterLastHandover() throws Exception {
        JsonNode order = threeStationOrder("K5");
        List<String> kots = stationIds.stream().map(s -> kotOfStation(order, s)).toList();
        for (int i = 0; i < 3; i++) {
            stepped(kds.get(i), kots.get(i), "PREPARING");
        }
        stepped(kds.get(0), kots.get(0), "READY");
        stepped(kds.get(1), kots.get(1), "READY");
        assertThat(broker.countAfterSettling("/topic/pos.orders", "ORDER_READY")).isZero();
        JsonNode notYet = reload(cashier, order);
        assertThat(notYet.get("kitchenReady").asBoolean()).isFalse();
        assertThat(notYet.get("status").asText()).isEqualTo("SENT_TO_KITCHEN");   // dine-in keeps its status while cooking

        stepped(kds.get(2), kots.get(2), "READY");
        List<BrokerMessages.Sent> ready = broker.await("/topic/pos.orders", "ORDER_READY", 1);
        assertThat(ready.get(0).data().get("orderId").asText()).isEqualTo(id(order));
        assertThat(ready.get(0).data().get("tableNumber").asText()).isEqualTo("K5");
        assertThat(reload(cashier, order).get("kitchenReady").asBoolean()).isTrue();
        JsonNode readyList = body(doGet(cashier, "/orders?kitchenReady=true"));
        assertThat(readyList.get("items")).hasSize(1);
        assertThat(readyList.at("/items/0/kitchenReady").asBoolean()).isTrue();
        assertThat(body(doGet(cashier, "/orders?kitchenReady=false")).get("items")).isEmpty();
        assertThat(broker.countAfterSettling("/topic/pos.orders", "ORDER_READY")).isEqualTo(1);   // once

        for (int i = 0; i < 2; i++) {
            stepped(kds.get(i), kots.get(i), "HANDED_OVER");
        }
        assertThat(reload(cashier, order).get("status").asText()).isEqualTo("SENT_TO_KITCHEN");
        stepped(kds.get(2), kots.get(2), "HANDED_OVER");
        JsonNode served = reload(cashier, order);
        assertThat(served.get("status").asText()).isEqualTo("SERVED");   // all handed over: served automatically
        assertThat(served.get("kitchenReady").asBoolean()).isFalse();
        // undo of the last handover within 10 s puts the order back
        undo(kds.get(2), kots.get(2)).andExpect(status().isOk());
        assertThat(reload(cashier, order).get("status").asText()).isEqualTo("SENT_TO_KITCHEN");
        assertThat(jdbc.queryForList("SELECT to_status FROM order_status_history WHERE order_id = ?::uuid", String.class, id(order)))
                .contains("SERVED");
    }

    @Test
    void P1_ORD_09_deliveryOrder_followsTheKitchen_preparingReady_andAssignedWhenARiderWaits() throws Exception {
        JsonNode order = sent(cashier, add(cashier, add(cashier, delivery(cashier), rice, 1), kottu, 1));
        String k1 = kotOfStation(order, stationIds.get(0));
        String k2 = kotOfStation(order, stationIds.get(1));
        stepped(kds.get(0), k1, "PREPARING");
        assertThat(reload(cashier, order).get("status").asText()).isEqualTo("PREPARING");
        stepped(kds.get(0), k1, "READY");
        assertThat(reload(cashier, order).get("status").asText()).isEqualTo("PREPARING");   // station 2 still working
        stepped(kds.get(1), k2, "PREPARING");
        stepped(kds.get(1), k2, "READY");
        JsonNode ready = reload(cashier, order);
        assertThat(ready.get("status").asText()).isEqualTo("READY");
        assertThat(ready.get("allowedActions").toString()).contains("ASSIGN_RIDER");
        undo(kds.get(1), k2).andExpect(status().isOk());
        assertThat(reload(cashier, order).get("status").asText()).isEqualTo("PREPARING");

        // a rider chosen while cooking: READY makes it ASSIGNED straight away (M1.2 section 3.7)
        JsonNode cooking = reload(cashier, order);
        doPost(cashier, "/orders/" + id(order) + "/rider", Map.of("riderId", rider("Ruwan"), "version", cooking.get("version").asInt()))
                .andExpect(status().isOk());
        stepped(kds.get(1), k2, "READY");
        JsonNode assigned = reload(cashier, order);
        assertThat(assigned.get("status").asText()).isEqualTo("ASSIGNED");
        assertThat(assigned.get("allowedActions").toString()).contains("MARK_PICKED_UP");
    }

    // ------------------------------------------------------------------ resend, cancelled lines

    @Test
    void P1_KDS_04_resend_makesARESENTCopyWithANewNumber_withoutCancelledLines_audited_refusedOnAMergedOrder() throws Exception {
        JsonNode order = add(cashier, add(cashier, dineIn(cashier, table("K6")), rice, 1), rice, 2);
        order = sent(cashier, order);
        String kot = kotOfStation(order, stationIds.get(0));
        // a line cancelled after the send (M1.4 makes these; here the flag is set directly)
        jdbc.update("UPDATE kot_line SET cancelled = true WHERE kot_id = ?::uuid AND order_line_id = ?::uuid", kot, lineId(order, 0));
        JsonNode original = body(doGet(kds.get(0), "/kots/" + kot));
        assertThat(original.get("lines").findValuesAsText("cancelled")).containsExactlyInAnyOrder("true", "false");

        JsonNode copy = body(doPost(cashier, "/kots/" + kot + "/resend", null).andExpect(status().isCreated()));
        assertThat(copy.get("resent").asBoolean()).isTrue();
        assertThat(copy.get("kotNo").asInt()).isGreaterThan(original.get("kotNo").asInt());
        assertThat(copy.get("status").asText()).isEqualTo("NEW");
        assertThat(copy.get("lines")).hasSize(1);
        assertThat(copy.at("/lines/0/qty").asInt()).isEqualTo(2);
        assertThat(open(kds.get(0))).hasSize(2);
        assertThat(broker.await("/topic/kitchen." + stationIds.get(0), "KOT_CREATED", 2)).hasSize(2);
        assertThat(reload(cashier, order).get("kots").get(1).get("resent").asBoolean()).isTrue();
        doGet(owner, "/audit-log?entityType=KOT&action=CREATE").andExpect(jsonPath("$.items[0].reason").value("Resent to the kitchen"));
        doPost(kds.get(0), "/kots/" + kot + "/resend", null).andExpect(forbidden());   // the kitchen has no ORDER_CREATE

        JsonNode target = dineIn(cashier, table("K7"));
        doPost(cashier, "/orders/" + id(order) + "/merge", Map.of("targetOrderId", id(target), "version", reload(cashier, order).get("version").asInt(),
                "targetVersion", target.get("version").asInt())).andExpect(status().isOk());
        doPost(cashier, "/kots/" + kot + "/resend", null).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
    }

    // ------------------------------------------------------------------ done list, reconnect reload

    @Test
    void P1_KDS_01_P1_KDS_02_P1_KDS_07_openOldestFirst_doneListOfTheLast2Hours_reloadShowsTicketsSentWhileAway() throws Exception {
        JsonNode first = sent(cashier, add(cashier, dineIn(cashier, table("K8")), rice, 1));
        JsonNode second = sent(cashier, add(cashier, dineIn(cashier, table("K9")), rice, 1));
        JsonNode list = open(kds.get(0));
        assertThat(list.get(0).get("orderId").asText()).isEqualTo(id(first));   // oldest first
        assertThat(list.get(1).get("orderId").asText()).isEqualTo(id(second));
        assertThat(body(doGet(kds.get(0), "/kots?status=NEW"))).hasSize(2);
        doGet(kds.get(0), "/kots?status=HANDED_OVER").andExpect(problem(422, "VALIDATION_FAILED"));

        String kot = kotOfStation(first, stationIds.get(0));
        stepped(kds.get(0), kot, "PREPARING");
        stepped(kds.get(0), kot, "READY");
        stepped(kds.get(0), kot, "HANDED_OVER");
        assertThat(open(kds.get(0))).hasSize(1);
        JsonNode done = body(doGet(kds.get(0), "/kots/done").andExpect(status().isOk()));
        assertThat(done).hasSize(1);
        assertThat(done.get(0).has("handedOverAt")).isTrue();

        clock.advance(Duration.ofMinutes(121));
        Session again = relogin(kds.get(0), kdsTerminals.get(0));
        assertThat(body(doGet(again, "/kots/done"))).isEmpty();
        // P1-KDS-07: a ticket sent while the screen was away is there on the next reload
        owner = asOwner();
        Session laterCashier = asRole(SystemRole.CASHIER);
        JsonNode third = sent(laterCashier, add(laterCashier, dineIn(laterCashier, table("K11")), rice, 1));
        assertThat(open(again).findValuesAsText("orderId")).contains(id(third), id(second));
    }

    // ------------------------------------------------------------------ heartbeat

    @Test
    void P1_KDS_06_heartbeat_offlineAfter30s_onlineAgainWithTheNextHeartbeat_withAlerts() throws Exception {
        doGet(cashier, "/kitchen/stations/status").andExpect(jsonPath("$[0].connection").value("UNKNOWN"));
        JsonNode hb = body(doPost(kds.get(0), "/kitchen/heartbeat", null).andExpect(status().isOk()));
        assertThat(hb.get("stationId").asText()).isEqualTo(stationIds.get(0));
        assertThat(hb.get("intervalSeconds").asInt()).isEqualTo(10);
        assertThat(hb.get("offlineAfterSeconds").asInt()).isEqualTo(30);
        assertThat(broker.await("/topic/pos.alerts", "STATION_ONLINE", 1).get(0).data().get("stationNumber").asInt()).isEqualTo(1);
        JsonNode statuses = body(doGet(cashier, "/kitchen/stations/status"));
        assertThat(statuses.get(0).get("connection").asText()).isEqualTo("ONLINE");
        assertThat(statuses.get(1).get("connection").asText()).isEqualTo("UNKNOWN");
        assertThat(statuses.get(0).has("lastHeartbeatAt")).isTrue();
        doPost(kds.get(0), "/kitchen/heartbeat", null).andExpect(status().isOk());
        assertThat(broker.countAfterSettling("/topic/pos.alerts", "STATION_ONLINE")).isEqualTo(1);   // only on the change

        clock.advance(Duration.ofSeconds(29));
        assertThat(monitor.checkOffline()).isZero();
        clock.advance(Duration.ofSeconds(2));
        assertThat(monitor.checkOffline()).isEqualTo(1);
        assertThat(broker.await("/topic/pos.alerts", "STATION_OFFLINE", 1).get(0).data().get("stationId").asText()).isEqualTo(stationIds.get(0));
        assertThat(monitor.checkOffline()).isZero();   // raised once
        doGet(cashier, "/kitchen/stations/status").andExpect(jsonPath("$[0].connection").value("OFFLINE"));

        doPost(kds.get(0), "/kitchen/heartbeat", null).andExpect(status().isOk());
        assertThat(broker.await("/topic/pos.alerts", "STATION_ONLINE", 2)).hasSize(2);
        doGet(cashier, "/kitchen/stations/status").andExpect(jsonPath("$[0].connection").value("ONLINE"));

        doPost(cashier, "/kitchen/heartbeat", null).andExpect(forbidden());   // no KDS_OPERATE
        doPost(login(OWNER, OWNER_PASSWORD, registerTerminal("ADMIN")), "/kitchen/heartbeat", null).andExpect(forbidden());   // not a kitchen screen
        doGet(kds.get(0), "/kitchen/stations/status").andExpect(forbidden());   // the Kitchen role has neither ORDER_VIEW nor KDS_VIEW_ALL
    }

    // ------------------------------------------------------------------ sessions

    @Test
    void ADR008_kitchenOperations_refuseAPersonalSession_TERMINAL_REQUIRED() throws Exception {
        JsonNode order = threeStationOrder("K10");
        String kot = kotOfStation(order, stationIds.get(0));
        Session personal = loginPersonal(OWNER, OWNER_PASSWORD);
        doGet(personal, "/kots").andExpect(problem(403, "TERMINAL_REQUIRED"));
        doGet(personal, "/kots/done").andExpect(problem(403, "TERMINAL_REQUIRED"));
        doGet(personal, "/kots/" + kot).andExpect(problem(403, "TERMINAL_REQUIRED"));
        doPost(personal, "/kots/" + kot + "/status", Map.of("status", "PREPARING")).andExpect(problem(403, "TERMINAL_REQUIRED"));
        doPost(personal, "/kots/" + kot + "/undo", null).andExpect(problem(403, "TERMINAL_REQUIRED"));
        doPost(personal, "/kots/" + kot + "/resend", null).andExpect(problem(403, "TERMINAL_REQUIRED"));
        doPost(personal, "/kitchen/heartbeat", null).andExpect(problem(403, "TERMINAL_REQUIRED"));
        doGet(personal, "/kitchen/stations/status").andExpect(problem(403, "TERMINAL_REQUIRED"));
        for (SystemRole role : List.of(SystemRole.RIDER, SystemRole.INVENTORY, SystemRole.HR, SystemRole.RECEPTIONIST)) {
            doPost(asRole(role), "/kots/" + kot + "/status", Map.of("status", "PREPARING")).andExpect(forbidden());
        }
    }
}
