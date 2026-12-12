package com.santhula.rms.orders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhula.rms.auth.domain.SystemRole;
import com.santhula.rms.support.IntegrationTestBase;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Shared setup of the M1.2 order tests: a fresh database, an owner and a cashier on POS terminals, a small menu
 * (one item per kitchen station, one with a required modifier group, one with a foreign price) and helpers for the
 * order operations.
 */
abstract class OrderTestSupport extends IntegrationTestBase {

    @Autowired
    JdbcTemplate jdbc;

    Session owner;
    Session cashier;
    String categoryId;
    List<String> stationIds = new ArrayList<>();
    /** Rice (station 1, 450.00 / foreign 600.00), Kottu (station 2, 800.00, no foreign), Juice (station 3, 300.00 / 400.00). */
    String rice;
    String kottu;
    String juice;
    /** Burger (station 2, 900.00) with the required group "Spice" (Mild 0.00, Hot 50.00, pick exactly 1) and optional "Extras". */
    String burger;
    String mild;
    String hot;
    String cheese;
    String egg;

    @BeforeEach
    void setUpOrders() throws Exception {
        resetDatabase();
        owner = asOwner();
        cashier = asRole(SystemRole.CASHIER);
        for (JsonNode s : body(doGet(owner, "/kitchen-stations"))) {
            stationIds.add(s.get("id").asText());
        }
        categoryId = body(doPost(owner, "/categories", Map.of("name", "Mains")).andExpect(status().isCreated())).get("id").asText();
        rice = item("RICE", "Rice", 0, "450.00", "600.00", List.of());
        kottu = item("KOTTU", "Kottu", 1, "800.00", null, List.of());
        juice = item("JUICE", "Juice", 2, "300.00", "400.00", List.of());
        JsonNode spice = body(doPost(owner, "/modifier-groups", Map.of("name", "Spice", "required", true, "minSelect", 1, "maxSelect", 1,
                "options", List.of(Map.of("name", "Mild", "priceDelta", "0.00"), Map.of("name", "Hot", "priceDelta", "50.00"))))
                .andExpect(status().isCreated()));
        JsonNode extras = body(doPost(owner, "/modifier-groups", Map.of("name", "Extras", "required", false, "minSelect", 0, "maxSelect", 2,
                "options", List.of(Map.of("name", "Cheese", "priceDelta", "100.00"), Map.of("name", "Egg", "priceDelta", "80.00"))))
                .andExpect(status().isCreated()));
        mild = spice.at("/options/0/id").asText();
        hot = spice.at("/options/1/id").asText();
        cheese = extras.at("/options/0/id").asText();
        egg = extras.at("/options/1/id").asText();
        burger = item("BURGER", "Burger", 1, "900.00", "1100.00", List.of(spice.get("id").asText(), extras.get("id").asText()));
    }

    String item(String code, String name, int station, String local, String foreign, List<String> groups) throws Exception {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("code", code);
        b.put("name", name);
        b.put("categoryId", categoryId);
        b.put("stationId", stationIds.get(station));
        b.put("localPrice", local);
        if (foreign != null) {
            b.put("foreignPrice", foreign);
        }
        b.put("modifierGroupIds", groups);
        return body(doPost(owner, "/menu-items", b).andExpect(status().isCreated())).get("id").asText();
    }

    String table(String number) throws Exception {
        return body(doPost(owner, "/tables", Map.of("number", number, "section", "Main", "seats", 4)).andExpect(status().isCreated()))
                .get("id").asText();
    }

    String deliveryArea(String fee) throws Exception {
        return body(doPost(owner, "/delivery-areas", Map.of("name", unique("Area "), "fee", fee)).andExpect(status().isCreated()))
                .get("id").asText();
    }

    String customer(String name, String creditStatus) throws Exception {
        return body(doPost(owner, "/customers", Map.of("name", name, "phone", "07" + (100_000_00 + SEQ_LOCAL.incrementAndGet()),
                "address", "12 Temple Road", "creditStatus", creditStatus)).andExpect(status().isCreated())).get("id").asText();
    }

    private static final java.util.concurrent.atomic.AtomicInteger SEQ_LOCAL = new java.util.concurrent.atomic.AtomicInteger();

    String rider(String name) throws Exception {
        return body(doPost(owner, "/riders", Map.of("name", name, "phone", "071" + (1_000_000 + SEQ_LOCAL.incrementAndGet())))
                .andExpect(status().isCreated())).get("id").asText();
    }

    // ------------------------------------------------------------------ orders

    ResultActions create(Session s, Object body) throws Exception {
        return perform(s, post(API + "/orders").header("Idempotency-Key", UUID.randomUUID().toString()), body);
    }

    JsonNode dineIn(Session s, String tableId) throws Exception {
        return body(create(s, Map.of("orderType", "DINE_IN", "dineIn", Map.of("tableId", tableId, "guests", 2)))
                .andExpect(status().isCreated()));
    }

    JsonNode takeaway(Session s) throws Exception {
        return body(create(s, Map.of("orderType", "TAKEAWAY")).andExpect(status().isCreated()));   // token assigned (CR-1)
    }

    JsonNode delivery(Session s) throws Exception {
        return body(create(s, Map.of("orderType", "DELIVERY", "customerId", customer("Delivery customer", "ACTIVE"),
                "delivery", Map.of("address", "5 Main St", "deliveryAreaId", deliveryArea("150.00")))).andExpect(status().isCreated()));
    }

    ResultActions addLine(Session s, JsonNode order, Map<String, Object> line) throws Exception {
        Map<String, Object> b = new LinkedHashMap<>(line);
        b.put("version", order.get("version").asInt());
        return doPost(s, "/orders/" + id(order) + "/lines", b);
    }

    JsonNode add(Session s, JsonNode order, String itemId, int qty, String... options) throws Exception {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("menuItemId", itemId);
        b.put("qty", qty);
        if (options.length > 0) {
            b.put("modifierOptionIds", List.of(options));
        }
        return body(addLine(s, order, b).andExpect(status().isOk()));
    }

    ResultActions action(Session s, JsonNode order, String action) throws Exception {
        return doPost(s, "/orders/" + id(order) + "/" + action, Map.of("version", order.get("version").asInt()));
    }

    ResultActions send(Session s, JsonNode order) throws Exception {
        return perform(s, post(API + "/orders/" + id(order) + "/send").header("Idempotency-Key", UUID.randomUUID().toString()),
                Map.of("version", order.get("version").asInt()));
    }

    JsonNode sent(Session s, JsonNode order) throws Exception {
        return body(send(s, order).andExpect(status().isOk()));
    }

    ResultActions removeLine(Session s, JsonNode order, String lineId) throws Exception {
        return perform(s, delete(API + "/orders/" + id(order) + "/lines/" + lineId).param("version", order.get("version").asText()), null);
    }

    JsonNode reload(Session s, JsonNode order) throws Exception {
        return body(doGet(s, "/orders/" + id(order)).andExpect(status().isOk()));
    }

    /** Sets an order's status directly: READY / PREPARING are driven by the kitchen screen from M1.3 (§3.7). */
    void forceStatus(JsonNode order, String status) {
        jdbc.update("UPDATE orders SET status = ? WHERE id = ?::uuid", status, id(order));
    }

    static String id(JsonNode order) {
        return order.get("id").asText();
    }

    static List<String> actions(JsonNode order) {
        List<String> list = new ArrayList<>();
        order.get("allowedActions").forEach(a -> list.add(a.asText()));
        return list;
    }

    static String lineId(JsonNode order, int index) {
        return order.get("lines").get(index).get("id").asText();
    }
}
