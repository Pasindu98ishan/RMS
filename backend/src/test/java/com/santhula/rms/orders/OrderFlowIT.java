package com.santhula.rms.orders;

import static com.santhula.rms.support.ProblemMatchers.fieldError;
import static com.santhula.rms.support.ProblemMatchers.problem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhula.rms.auth.domain.SystemRole;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.ExecutorSubscribableChannel;

/**
 * Send to kitchen, KOTs, the dine-in / takeaway state machine, hold / recall, header update and the STOMP events
 * (P1-DIN-02/03, P1-KOT-01, P1-ORD-07, P1-ORD-09, P1-TKW-02, P1-DIN-04; m1.2-scope.md §3, §4).
 */
class OrderFlowIT extends OrderTestSupport {

    @Autowired
    @Qualifier("brokerChannel")
    ExecutorSubscribableChannel brokerChannel;

    // ------------------------------------------------------------------ send, KOTs

    @Test
    void P1_KOT_01_send_makesOneKotPerStation_numberedPerDay_andMarksTheLinesSent() throws Exception {
        JsonNode order = dineIn(cashier, table("C1"));
        order = add(cashier, order, rice, 2);
        order = add(cashier, order, kottu, 1);
        order = add(cashier, order, juice, 1);
        order = add(cashier, order, rice, 1);   // second rice line: same station as the first
        assertThat(actions(order)).contains("SEND_TO_KITCHEN", "EDIT_LINES", "ADD_LINE", "HOLD");

        JsonNode sent = sent(cashier, order);
        assertThat(sent.get("status").asText()).isEqualTo("SENT_TO_KITCHEN");
        assertThat(sent.get("kots")).hasSize(3);
        assertThat(sent.at("/kots/0/kotNo").asInt()).isEqualTo(1);
        assertThat(sent.at("/kots/1/kotNo").asInt()).isEqualTo(2);
        assertThat(sent.at("/kots/2/kotNo").asInt()).isEqualTo(3);
        assertThat(sent.at("/kots/0/status").asText()).isEqualTo("NEW");
        assertThat(sent.at("/kots/0/kitchenStationId").asText()).isEqualTo(stationIds.get(0));
        assertThat(sent.at("/kots/0/kitchenStationName").asText()).isEqualTo("Kitchen 1");
        assertThat(sent.at("/kots/0/lines")).hasSize(2);
        assertThat(sent.at("/kots/0/lines/0/name").asText()).isEqualTo("Rice");
        assertThat(sent.at("/kots/0/lines/0/qty").asInt()).isEqualTo(2);
        sent.get("lines").forEach(l -> assertThat(l.get("status").asText()).isEqualTo("SENT"));
        assertThat(actions(sent)).doesNotContain("SEND_TO_KITCHEN", "EDIT_LINES", "HOLD").contains("MARK_SERVED", "ADD_LINE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM order_status_history WHERE order_id = ?::uuid", Integer.class, id(order))).isEqualTo(2);
    }

    @Test
    void P1_DIN_03_sendMore_makesANewKotForTheNewLinesOnly_andServedGoesBackToSent() throws Exception {
        JsonNode order = dineIn(cashier, table("C2"));
        order = add(cashier, order, rice, 1);
        order = sent(cashier, order);
        assertThat(order.get("kots")).hasSize(1);

        order = body(action(cashier, order, "served").andExpect(status().isOk()));
        assertThat(order.get("status").asText()).isEqualTo("SERVED");
        assertThat(actions(order)).doesNotContain("MARK_SERVED");

        order = add(cashier, order, juice, 2);
        assertThat(actions(order)).contains("SEND_TO_KITCHEN");
        order = sent(cashier, order);
        assertThat(order.get("status").asText()).isEqualTo("SENT_TO_KITCHEN");
        assertThat(order.get("kots")).hasSize(2);
        assertThat(order.at("/kots/0/lines")).hasSize(1);
        assertThat(order.at("/kots/1/lines")).hasSize(1);
        assertThat(order.at("/kots/1/lines/0/name").asText()).isEqualTo("Juice");
        assertThat(order.at("/kots/1/kotNo").asInt()).isEqualTo(2);

        // sending with nothing new is refused
        send(cashier, order).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION")).andExpect(jsonPath("$.detail").value("There are no new items to send to the kitchen."));
    }

    @Test
    void P1_KOT_01_kotNumbersRestartOnTheNextBusinessDay() throws Exception {
        String tomorrowsTable = table("C4");   // the owner's token expires when the clock moves on
        JsonNode order = add(cashier, dineIn(cashier, table("C3")), rice, 1);
        assertThat(sent(cashier, order).at("/kots/0/kotNo").asInt()).isEqualTo(1);
        clock.advance(java.time.Duration.ofDays(1));
        Session today = asRole(SystemRole.CASHIER);
        JsonNode next = add(today, dineIn(today, tomorrowsTable), rice, 1);
        assertThat(sent(today, next).at("/kots/0/kotNo").asInt()).isEqualTo(1);
    }

    @Test
    void P1_ORD_10_sendIsIdempotent_sameKeyReturnsTheSameResponseAndMakesOneKot() throws Exception {
        JsonNode order = add(cashier, dineIn(cashier, table("C5")), rice, 1);
        UUID key = UUID.randomUUID();
        JsonNode first = body(perform(cashier, post(API + "/orders/" + id(order) + "/send").header("Idempotency-Key", key.toString()),
                Map.of("version", order.get("version").asInt())).andExpect(status().isOk()));
        JsonNode second = body(perform(cashier, post(API + "/orders/" + id(order) + "/send").header("Idempotency-Key", key.toString()),
                Map.of("version", order.get("version").asInt())).andExpect(status().isOk()));
        assertThat(second).isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM kot WHERE order_id = ?::uuid", Integer.class, id(order))).isEqualTo(1);
        perform(cashier, post(API + "/orders/" + id(order) + "/send").header("Idempotency-Key", key.toString()), Map.of("version", 99))
                .andExpect(problem(422, "IDEMPOTENCY_MISMATCH"));
        perform(cashier, post(API + "/orders/" + id(order) + "/send"), Map.of("version", 1)).andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ state machine, dine-in

    @Test
    void P1_ORD_09_dineIn_everyIllegalMoveIs409_withAReadableMessage() throws Exception {
        JsonNode order = dineIn(cashier, table("D1"));
        // empty OPEN order: nothing to send, not served yet
        send(cashier, order).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        action(cashier, order, "served").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"))
                .andExpect(jsonPath("$.detail").value("This order cannot be marked served while it is open."));
        action(cashier, order, "recall").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        action(cashier, order, "picked-up").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        action(cashier, order, "delivered").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));

        order = sent(cashier, add(cashier, order, rice, 1));
        action(cashier, order, "hold").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));        // has sent lines
        order = body(action(cashier, order, "served").andExpect(status().isOk()));
        action(cashier, order, "served").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));      // served twice
        assertThat(actions(order)).containsExactlyInAnyOrder("UPDATE_ORDER", "ADD_LINE", "CHANGE_PRICE_LIST", "MOVE_TABLE", "MERGE");
    }

    @Test
    void P1_ORD_09_allowedActions_followThePermissionsOfTheCaller() throws Exception {
        JsonNode order = add(cashier, dineIn(cashier, table("D2")), rice, 1);
        order = add(cashier, order, juice, 1);
        Session reception = asRole(SystemRole.RECEPTIONIST);
        JsonNode seenByReception = reload(reception, order);
        assertThat(actions(seenByReception)).contains("SEND_TO_KITCHEN", "SPLIT", "MERGE", "MOVE_TABLE");   // reception holds ORDER_TABLE_OPS
        jdbc.update("DELETE FROM role_permission WHERE role_id = ?::uuid AND permission_id = (SELECT id FROM permission WHERE code = 'ORDER_TABLE_OPS')",
                SystemRole.RECEPTIONIST.id().toString());
        Session reception2 = asRole(SystemRole.RECEPTIONIST);
        assertThat(actions(reload(reception2, order))).contains("SEND_TO_KITCHEN").doesNotContain("SPLIT", "MERGE", "MOVE_TABLE");
    }

    // ------------------------------------------------------------------ takeaway

    @Test
    void P1_TKW_02_takeawaySend_isRefusedBeforePayment_409() throws Exception {
        JsonNode order = add(cashier, takeaway(cashier), rice, 1);
        assertThat(actions(order)).doesNotContain("SEND_TO_KITCHEN").contains("HOLD", "ADD_LINE");
        send(cashier, order).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"))
                .andExpect(jsonPath("$.detail").value("Takeaway orders are sent to the kitchen only after payment."));
        action(cashier, order, "served").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        assertThat(reload(cashier, order).get("status").asText()).isEqualTo("OPEN");
    }

    // ------------------------------------------------------------------ hold / recall

    @Test
    void P1_ORD_07_holdAndRecall_perTerminalList_anyTerminalMayRecall_heldOrderIsParked() throws Exception {
        JsonNode order = add(cashier, takeaway(cashier), rice, 1);
        JsonNode held = body(action(cashier, order, "hold").andExpect(status().isOk()));
        assertThat(held.get("held").asBoolean()).isTrue();
        assertThat(actions(held)).containsExactly("RECALL");

        // a parked order refuses every other action
        addLine(cashier, held, Map.of("menuItemId", juice, "qty", 1)).andExpect(problem(409, "ORDER_HELD"));
        action(cashier, held, "hold").andExpect(problem(409, "ORDER_HELD"));
        send(cashier, held).andExpect(problem(409, "ORDER_HELD"));
        removeLine(cashier, held, lineId(held, 0)).andExpect(problem(409, "ORDER_HELD"));

        JsonNode otherOrder = takeaway(cashier);   // not held
        Session other = asRole(SystemRole.CASHIER);
        JsonNode heldList = body(doGet(cashier, "/orders?held=true&terminalId=" + cashier.terminalId()).andExpect(status().isOk()));
        assertThat(heldList.get("items")).hasSize(1);
        assertThat(heldList.at("/items/0/id").asText()).isEqualTo(id(order));
        assertThat(heldList.at("/items/0/lineCount").asInt()).isEqualTo(1);
        assertThat(body(doGet(other, "/orders?held=true&terminalId=" + other.terminalId())).get("items")).isEmpty();
        assertThat(body(doGet(other, "/orders?held=true")).get("items")).hasSize(1);   // visible to every terminal

        JsonNode recalled = body(action(other, held, "recall").andExpect(status().isOk()));
        assertThat(recalled.get("held").asBoolean()).isFalse();
        assertThat(actions(recalled)).contains("ADD_LINE", "HOLD");
        action(other, recalled, "recall").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        assertThat(otherOrder).isNotNull();
    }

    // ------------------------------------------------------------------ list

    @Test
    void P1_ORD_07_listOrders_liveByDefault_filtersByTypeStatusTable_pagedNewestFirst() throws Exception {
        String t1 = table("E1");
        JsonNode a = add(cashier, dineIn(cashier, t1), rice, 1);
        JsonNode b = takeaway(cashier);
        JsonNode c = sent(cashier, add(cashier, dineIn(cashier, table("E2")), juice, 1));

        JsonNode live = body(doGet(cashier, "/orders").andExpect(status().isOk()));
        assertThat(live.get("totalItems").asInt()).isEqualTo(3);
        assertThat(live.at("/items/0/id").asText()).isEqualTo(id(c));      // newest first
        assertThat(live.at("/items/0/tableNumber").asText()).isEqualTo("E2");
        assertThat(live.at("/items/0/total").asText()).isEqualTo("300.00");
        assertThat(live.at("/items/0/terminal/id").asText()).isEqualTo(cashier.terminalId().toString());
        assertThat(body(doGet(cashier, "/orders?orderType=TAKEAWAY")).get("items")).hasSize(1);
        assertThat(body(doGet(cashier, "/orders?status=SENT_TO_KITCHEN")).get("items")).hasSize(1);
        assertThat(body(doGet(cashier, "/orders?status=OPEN&status=SENT_TO_KITCHEN")).get("items")).hasSize(3);
        assertThat(body(doGet(cashier, "/orders?tableId=" + t1)).get("items")).hasSize(1);
        assertThat(body(doGet(cashier, "/orders?size=2&page=1")).get("items")).hasSize(1);
        doGet(cashier, "/orders?status=NOPE").andExpect(status().isBadRequest());
        assertThat(a).isNotNull();
        assertThat(b).isNotNull();

        // an order still open from yesterday stays on the POS (live list), but is not in today's status filter
        clock.advance(java.time.Duration.ofDays(1));
        Session today = asRole(SystemRole.CASHIER);
        assertThat(body(doGet(today, "/orders")).get("items")).hasSize(3);
        assertThat(body(doGet(today, "/orders?status=OPEN")).get("items")).isEmpty();
    }

    // ------------------------------------------------------------------ update header

    @Test
    void P1_DIN_01_updateOrder_guestsWaiter_takeawayName_deliveryAddressAndArea_audited() throws Exception {
        JsonNode dine = dineIn(cashier, table("F1"));
        JsonNode changed = body(doPut(cashier, "/orders/" + id(dine), Map.of("dineIn", Map.of("guests", 6, "waiterName", "Nimal"),
                "version", dine.get("version").asInt())).andExpect(status().isOk()));
        assertThat(changed.at("/dineIn/guests").asInt()).isEqualTo(6);
        assertThat(changed.at("/dineIn/waiterName").asText()).isEqualTo("Nimal");
        assertThat(changed.get("version").asInt()).isGreaterThan(dine.get("version").asInt());
        doPut(cashier, "/orders/" + id(dine), Map.of("version", changed.get("version").asInt())).andExpect(fieldError("dineIn"));
        doPut(cashier, "/orders/" + id(dine), Map.of("dineIn", Map.of("guests", 0), "version", changed.get("version").asInt()))
                .andExpect(fieldError("dineIn.guests"));
        doGet(owner, "/audit-log?entityType=ORDER&action=UPDATE&entityId=" + id(dine))
                .andExpect(jsonPath("$.items[0].before.guests").value(2)).andExpect(jsonPath("$.items[0].after.guests").value(6));

        JsonNode tk = takeaway(cashier);
        JsonNode named = body(doPut(cashier, "/orders/" + id(tk), Map.of("takeaway", Map.of("takeawayName", "Sunil"), "version", tk.get("version").asInt()))
                .andExpect(status().isOk()));
        assertThat(named.at("/takeaway/takeawayName").asText()).isEqualTo("Sunil");
        assertThat(named.at("/takeaway/tokenNo").asText()).isEqualTo(tk.at("/takeaway/tokenNo").asText());   // CR-1: the token stays
        JsonNode unnamed = body(doPut(cashier, "/orders/" + id(tk), Map.of("takeaway", Map.of(), "version", named.get("version").asInt()))
                .andExpect(status().isOk()));   // the name is optional (CR-1); left out = cleared
        assertThat(unnamed.at("/takeaway/takeawayName").isMissingNode()).isTrue();
        assertThat(unnamed.at("/takeaway/tokenNo").asText()).isEqualTo(tk.at("/takeaway/tokenNo").asText());

        JsonNode del = delivery(cashier);
        String area2 = deliveryArea("400.00");
        JsonNode moved = body(doPut(cashier, "/orders/" + id(del), Map.of("customerId", del.at("/customer/id").asText(),
                "delivery", Map.of("address", "9 New Rd", "deliveryAreaId", area2), "version", del.get("version").asInt())).andExpect(status().isOk()));
        assertThat(moved.at("/delivery/deliveryFee").asText()).isEqualTo("400.00");
        assertThat(moved.at("/delivery/address").asText()).isEqualTo("9 New Rd");
        assertThat(moved.get("total").asText()).isEqualTo("400.00");   // the fee is copied, no service charge on it
    }

    @Test
    void updateOrder_afterSend_stillAllowedForTheHeader() throws Exception {
        JsonNode order = sent(cashier, add(cashier, dineIn(cashier, table("F2")), rice, 1));
        doPut(cashier, "/orders/" + id(order), Map.of("dineIn", Map.of("guests", 3), "version", order.get("version").asInt())).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ ordering point (P1-FLOOR-02)

    @Test
    void P1_FLOOR_02_theOrderStoresTheOrderingPoint_derivedFromThePosTypeWhenTheTerminalHasNone() throws Exception {
        // cashier terminal without an ordering point: the default of its type
        JsonNode cashierOrder = dineIn(cashier, table("Z1"));
        assertThat(cashierOrder.at("/orderingPoint/name").asText()).isEqualTo("Cashier");

        // reception terminal without one: Reception
        String username = createUser(owner, SystemRole.RECEPTIONIST, null);
        Session reception = login(username, PASSWORD, registerTerminal("RECEPTION_POS"));
        JsonNode receptionOrder = dineIn(reception, table("Z2"));
        assertThat(receptionOrder.at("/orderingPoint/name").asText()).isEqualTo("Reception");
        assertThat(reload(reception, receptionOrder).at("/orderingPoint/id").asText()).isEqualTo(receptionOrder.at("/orderingPoint/id").asText());

        // a terminal that has its own ordering point keeps it, whatever its type
        String receptionPoint = null;
        for (JsonNode point : body(doGet(owner, "/ordering-points").andExpect(status().isOk()))) {
            if (point.get("name").asText().equals("Reception")) {
                receptionPoint = point.get("id").asText();
            }
        }
        Map<String, Object> terminalBody = new java.util.LinkedHashMap<>();
        terminalBody.put("credentials", Map.of("username", OWNER, "password", OWNER_PASSWORD));
        terminalBody.put("name", unique("T-"));
        terminalBody.put("type", "CASHIER_POS");
        terminalBody.put("orderingPointId", receptionPoint);
        JsonNode registered = body(mvc.perform(post(API + "/terminals").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(terminalBody))).andExpect(status().isCreated()));
        Session explicit = login(createUser(owner, SystemRole.CASHIER, null), PASSWORD,
                new TerminalKey(java.util.UUID.fromString(registered.at("/terminal/id").asText()), registered.get("deviceToken").asText()));
        assertThat(dineIn(explicit, table("Z3")).at("/orderingPoint/name").asText()).isEqualTo("Reception");

        // a split order is taken at the caller's terminal, so it carries that terminal's ordering point
        JsonNode order = add(reception, add(reception, dineIn(reception, table("Z4")), rice, 1), juice, 1);
        JsonNode result = body(perform(reception, post(API + "/orders/" + id(order) + "/split").header("Idempotency-Key", java.util.UUID.randomUUID().toString()),
                Map.of("lineIds", java.util.List.of(lineId(order, 0)), "tableId", table("Z5"), "guests", 1, "version", order.get("version").asInt()))
                .andExpect(status().isCreated()));
        assertThat(result.at("/created/orderingPoint/name").asText()).isEqualTo("Reception");
    }

    // ------------------------------------------------------------------ events

    @Test
    void P1_DIN_04_orderAndTableChanges_arePublishedOnPosOrders_afterCommit() throws Exception {
        List<String> messages = new java.util.concurrent.CopyOnWriteArrayList<>();
        org.springframework.messaging.MessageHandler handler = (Message<?> m) -> {
            if (m.getPayload() instanceof byte[] bytes && String.valueOf(m.getHeaders().get("simpDestination")).equals("/topic/pos.orders")) {
                messages.add(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
            }
        };
        brokerChannel.subscribe(handler);
        try {
            JsonNode order = dineIn(cashier, table("G1"));
            JsonNode withLine = add(cashier, order, rice, 1);
            addLine(cashier, order, Map.of("menuItemId", juice, "qty", 1)).andExpect(problem(409, "VERSION_CONFLICT"));
            sent(cashier, withLine);

            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(() -> {
                String all = String.join(" ", messages);
                assertThat(all).contains("\"event\":\"ORDER_CHANGED\"").contains("\"event\":\"TABLE_STATUS_CHANGED\"")
                        .contains("\"version\":").contains("\"status\":\"OCCUPIED\"").contains("\"status\":\"SENT_TO_KITCHEN\"").contains(id(order));
            });
            JsonNode last = new com.fasterxml.jackson.databind.ObjectMapper().readTree(messages.get(messages.size() - 1));
            assertThat(last.get("id").asText()).isNotEmpty();
            assertThat(last.get("at").asText()).isNotEmpty();
        } finally {
            brokerChannel.unsubscribe(handler);
        }
    }
}
