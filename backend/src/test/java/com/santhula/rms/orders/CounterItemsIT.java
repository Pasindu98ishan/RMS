package com.santhula.rms.orders;

import static com.santhula.rms.support.ProblemMatchers.fieldError;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhula.rms.auth.domain.SystemRole;
import com.santhula.rms.support.BrokerMessages;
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

/**
 * Owner change requests CR-3 (counter items, client decision 11) and the CR-1 token on the kitchen ticket
 * (m1.3-scope.md section 9, contract 0.6.0).
 */
class CounterItemsIT extends OrderTestSupport {

    @Autowired
    @Qualifier("brokerChannel")
    ExecutorSubscribableChannel brokerChannel;

    private BrokerMessages broker;
    /** Bottled water: a counter item (no station). */
    private String water;

    @BeforeEach
    void counterItems() throws Exception {
        broker = new BrokerMessages(brokerChannel);
        water = counterItem("WATER", "Bottled water", "150.00");
    }

    @AfterEach
    void closeBroker() {
        broker.close();
    }

    private String counterItem(String code, String name, String price) throws Exception {
        return body(doPost(owner, "/menu-items", Map.of("code", code, "name", name, "categoryId", categoryId, "localPrice", price,
                "counterItem", true)).andExpect(status().isCreated())).get("id").asText();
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

    private List<String> orderReadyEventsFor(JsonNode order) {
        List<String> ids = new ArrayList<>();
        broker.events("/topic/pos.orders", "ORDER_READY").forEach(e -> ids.add(e.data().get("orderId").asText()));
        return ids.stream().filter(id(order)::equals).toList();
    }

    // ------------------------------------------------------------------ menu (P1-MENU-07)

    @Test
    void P1_MENU_07_CR3_counterItem_hasNoStation_aKitchenItemStillNeedsExactlyOne() throws Exception {
        JsonNode item = body(doGet(owner, "/menu-items/" + water).andExpect(status().isOk()));
        assertThat(item.get("counterItem").asBoolean()).isTrue();
        assertThat(item.has("stationId")).isFalse();
        assertThat(item.has("stationName")).isFalse();

        Map<String, Object> noStation = Map.of("code", "NOST", "name", "No station", "categoryId", categoryId, "localPrice", "10.00");
        doPost(owner, "/menu-items", noStation).andExpect(fieldError("stationId"));
        doPost(owner, "/menu-items", Map.of("code", "BOTH", "name", "Both", "categoryId", categoryId, "localPrice", "10.00",
                "counterItem", true, "stationId", stationIds.get(0))).andExpect(fieldError("stationId"));
        JsonNode rice = body(doGet(owner, "/menu-items/" + this.rice));
        assertThat(rice.get("counterItem").asBoolean()).isFalse();
        assertThat(rice.get("stationId").asText()).isEqualTo(stationIds.get(0));

        // a kitchen item becomes a counter item and back (full replacement; omitted counterItem = false)
        Map<String, Object> put = new LinkedHashMap<>(Map.of("code", "RICE", "name", "Rice", "categoryId", categoryId, "localPrice", "450.00",
                "foreignPrice", "600.00", "active", true, "counterItem", true, "version", rice.get("version").asInt()));
        JsonNode counter = body(doPut(owner, "/menu-items/" + this.rice, put).andExpect(status().isOk()));
        assertThat(counter.get("counterItem").asBoolean()).isTrue();
        assertThat(counter.has("stationId")).isFalse();
        put.remove("counterItem");
        put.put("stationId", stationIds.get(1));
        put.put("version", counter.get("version").asInt());
        JsonNode back = body(doPut(owner, "/menu-items/" + this.rice, put).andExpect(status().isOk()));
        assertThat(back.get("counterItem").asBoolean()).isFalse();
        assertThat(back.get("stationName").asText()).isEqualTo("Kitchen 2");
        doGet(owner, "/audit-log?entityType=MENU_ITEM&action=UPDATE&entityId=" + this.rice)
                .andExpect(jsonPath("$.items[1].after.counterItem").value(true));

        // the POS menu and the item list show the flag
        JsonNode pos = body(doGet(cashier, "/menu/pos").andExpect(status().isOk()));
        JsonNode posWater = null;
        for (JsonNode c : pos.get("categories")) {
            for (JsonNode i : c.get("items")) {
                if (i.get("id").asText().equals(water)) {
                    posWater = i;
                }
            }
        }
        assertThat(posWater).isNotNull();
        assertThat(posWater.get("counterItem").asBoolean()).isTrue();
        assertThat(posWater.has("stationId")).isFalse();
        JsonNode list = body(doGet(owner, "/menu-items?search=WATER")).get("items");
        assertThat(list.get(0).get("counterItem").asBoolean()).isTrue();
        assertThat(list.get(0).has("stationName")).isFalse();
        doPost(asRole(SystemRole.CASHIER), "/menu-items", Map.of("code", "X1", "name", "X", "categoryId", categoryId,
                "localPrice", "1.00", "counterItem", true)).andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ send (P1-KOT-01, P1-KDS-03, P1-ORD-09)

    @Test
    void P1_KOT_01_P1_KDS_03_CR3_mixedOrder_kotOnlyForKitchenLines_counterLineSentWithoutKot_readyWhenTheKitchenIs() throws Exception {
        JsonNode order = add(cashier, dineIn(cashier, table("C1")), rice, 1);
        order = add(cashier, order, water, 2);
        assertThat(order.at("/lines/1/counterItem").asBoolean()).isTrue();
        assertThat(order.at("/lines/1").has("kitchenStationId")).isFalse();
        assertThat(order.at("/lines/0/counterItem").asBoolean()).isFalse();

        JsonNode sent = sent(cashier, order);
        assertThat(sent.get("status").asText()).isEqualTo("SENT_TO_KITCHEN");
        assertThat(sent.at("/lines/0/status").asText()).isEqualTo("SENT");
        assertThat(sent.at("/lines/1/status").asText()).isEqualTo("SENT");
        assertThat(sent.get("kots")).hasSize(1);
        assertThat(sent.at("/kots/0/lines")).hasSize(1);
        assertThat(sent.at("/kots/0/lines/0/orderLineId").asText()).isEqualTo(lineId(sent, 0));
        assertThat(sent.get("kitchenReady").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM kot", Integer.class)).isEqualTo(1);

        // the counter line does not hold the order back: READY on the one KOT makes it kitchenReady with ORDER_READY
        TerminalKey kds = kitchenTerminal(stationIds.get(0));
        Session cook = login(createUser(owner, SystemRole.KITCHEN, null), PASSWORD, kds);
        String kot = sent.at("/kots/0/id").asText();
        doPost(cook, "/kots/" + kot + "/status", Map.of("status", "PREPARING")).andExpect(status().isOk());
        doPost(cook, "/kots/" + kot + "/status", Map.of("status", "READY")).andExpect(status().isOk());
        assertThat(reload(cashier, sent).get("kitchenReady").asBoolean()).isTrue();
        broker.await("/topic/pos.orders", "ORDER_READY", 1);
        assertThat(orderReadyEventsFor(sent)).hasSize(1);
    }

    @Test
    void P1_ORD_09_P1_KDS_03_CR3_counterOnlyOrders_dineInServedOnSend_deliveryReady_noKotNoOrderReady() throws Exception {
        JsonNode dine = sent(cashier, add(cashier, dineIn(cashier, table("C2")), water, 1));
        assertThat(dine.get("status").asText()).isEqualTo("SERVED");
        assertThat(dine.get("kots")).isEmpty();
        assertThat(dine.at("/lines/0/status").asText()).isEqualTo("SENT");
        assertThat(dine.get("kitchenReady").asBoolean()).isFalse();   // served already, like a dine-in whose KOTs were handed over

        JsonNode del = sent(cashier, add(cashier, delivery(cashier), water, 3));
        assertThat(del.get("status").asText()).isEqualTo("READY");
        assertThat(del.get("kots")).isEmpty();
        assertThat(del.get("kitchenReady").asBoolean()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM kot", Integer.class)).isZero();

        // the POS Ready list (kitchenReady filter) and the summaries agree
        JsonNode ready = body(doGet(cashier, "/orders?kitchenReady=true").andExpect(status().isOk())).get("items");
        assertThat(ready).hasSize(1);
        assertThat(ready.get(0).get("id").asText()).isEqualTo(id(del));
        assertThat(ready.get(0).get("kitchenReady").asBoolean()).isTrue();
        JsonNode notReady = body(doGet(cashier, "/orders?kitchenReady=false")).get("items");
        assertThat(notReady.findValuesAsText("id")).contains(id(dine)).doesNotContain(id(del));
        JsonNode all = body(doGet(cashier, "/orders")).get("items");
        for (JsonNode s : all) {
            assertThat(s.get("kitchenReady").asBoolean()).isEqualTo(s.get("id").asText().equals(id(del)));
        }

        // nothing came from a kitchen: no ORDER_READY, no KOT_CREATED
        assertThat(orderReadyEventsFor(dine)).isEmpty();
        assertThat(orderReadyEventsFor(del)).isEmpty();
        for (String stationId : stationIds) {
            assertThat(broker.events("/topic/kitchen." + stationId, "KOT_CREATED")).isEmpty();
        }
    }

    @Test
    void P1_ORD_09_CR3_onlyCounterLinesSentToAnOrderWithKots_leaveItsStatus_andALineKeepsItsSnapshot() throws Exception {
        JsonNode order = sent(cashier, add(cashier, dineIn(cashier, table("C3")), rice, 1));
        JsonNode again = sent(cashier, add(cashier, order, water, 1));
        assertThat(again.get("status").asText()).isEqualTo("SENT_TO_KITCHEN");
        assertThat(again.get("kots")).hasSize(1);

        // the line snapshots the flag: making Kottu a counter item after it was added still sends it to its kitchen
        JsonNode pending = add(cashier, again, kottu, 1);
        JsonNode k = body(doGet(owner, "/menu-items/" + kottu));
        doPut(owner, "/menu-items/" + kottu, Map.of("code", "KOTTU", "name", "Kottu", "categoryId", categoryId, "localPrice", "800.00",
                "active", true, "counterItem", true, "version", k.get("version").asInt())).andExpect(status().isOk());
        JsonNode third = sent(cashier, pending);
        assertThat(third.get("kots")).hasSize(2);
        assertThat(third.at("/lines/2/counterItem").asBoolean()).isFalse();
        assertThat(third.at("/kots/1/kitchenStationId").asText()).isEqualTo(stationIds.get(1));
        // a new Kottu line is now a counter line
        JsonNode fourth = add(cashier, third, kottu, 1);
        assertThat(fourth.at("/lines/3/counterItem").asBoolean()).isTrue();
    }

    @Test
    void P1_ORD_05_CR3_customItem_canBeACounterItem_stationOrCounterExactlyOne() throws Exception {
        JsonNode order = dineIn(cashier, table("C4"));
        JsonNode ok = body(addLine(cashier, order, Map.of("qty", 1, "customItem", Map.of("description", "Extra water jug", "unitPrice", "50.00",
                "counterItem", true))).andExpect(status().isOk()));
        assertThat(ok.at("/lines/0/custom").asBoolean()).isTrue();
        assertThat(ok.at("/lines/0/counterItem").asBoolean()).isTrue();
        assertThat(ok.at("/lines/0").has("kitchenStationId")).isFalse();
        addLine(cashier, ok, Map.of("qty", 1, "customItem", Map.of("description", "x", "unitPrice", "10.00", "counterItem", true,
                "kitchenStationId", stationIds.get(0)))).andExpect(fieldError("customItem.kitchenStationId"));
        addLine(cashier, ok, Map.of("qty", 1, "customItem", Map.of("description", "x", "unitPrice", "10.00")))
                .andExpect(fieldError("customItem.kitchenStationId"));
        JsonNode kitchen = body(addLine(cashier, ok, Map.of("qty", 1, "customItem", Map.of("description", "Cake", "unitPrice", "900.00",
                "kitchenStationId", stationIds.get(2)))).andExpect(status().isOk()));
        assertThat(kitchen.at("/lines/1/counterItem").asBoolean()).isFalse();
        JsonNode sent = sent(cashier, kitchen);
        assertThat(sent.get("kots")).hasSize(1);
        assertThat(sent.at("/kots/0/kitchenStationId").asText()).isEqualTo(stationIds.get(2));
    }

    // ------------------------------------------------------------------ CR-1 token

    @Test
    void P1_TKW_01_CR1_creditTakeaway_getsATokenToo_andTheOrderListShowsIt() throws Exception {
        String customer = customer("Nimali", "ACTIVE");
        JsonNode credit = body(create(cashier, Map.of("orderType", "CREDIT", "serviceMode", "TAKEAWAY", "customerId", customer))
                .andExpect(status().isCreated()));
        JsonNode plain = takeaway(cashier);
        assertThat(credit.at("/takeaway/tokenNo").asText()).isEqualTo("1");
        assertThat(plain.at("/takeaway/tokenNo").asText()).isEqualTo("2");
        JsonNode list = body(doGet(cashier, "/orders")).get("items");
        assertThat(list.findValuesAsText("tokenNo")).containsExactlyInAnyOrder("1", "2");
        // takeaway orders reach the kitchen only after payment (M1.4); the KOT payload carries the token (KotPayloadTest)
    }
}
