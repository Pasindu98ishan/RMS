package com.santhula.rms.orders;

import static com.santhula.rms.support.ProblemMatchers.fieldError;
import static com.santhula.rms.support.ProblemMatchers.forbidden;
import static com.santhula.rms.support.ProblemMatchers.problem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhula.rms.auth.domain.SystemRole;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Order lines (P1-ORD-03/04/05, P1-CAN-01, P1-MENU-04/06, m1.2-scope.md §3.9, §3.10). */
class OrderLinesIT extends OrderTestSupport {

    @Test
    void P1_ORD_04_addLine_snapshotsNamePriceAndModifiers_totalsAreCalculatedByTheServer() throws Exception {
        jdbc.update("UPDATE service_charge_rule SET rate = 10.00 WHERE order_type = 'DINE_IN'");
        JsonNode order = dineIn(cashier, table("A1"));

        order = add(cashier, order, burger, 2, hot, cheese);
        JsonNode line = order.get("lines").get(0);
        assertThat(line.get("name").asText()).isEqualTo("Burger");
        assertThat(line.get("lineNo").asInt()).isEqualTo(1);
        assertThat(line.get("unitPrice").asText()).isEqualTo("900.00");
        assertThat(line.get("modifiersTotal").asText()).isEqualTo("150.00");
        assertThat(line.get("lineAmount").asText()).isEqualTo("2100.00");   // 2 x (900 + 50 + 100)
        assertThat(line.get("status").asText()).isEqualTo("PENDING");
        assertThat(line.get("modifiers")).hasSize(2);
        assertThat(line.get("kitchenStationId").asText()).isEqualTo(stationIds.get(1));
        assertThat(order.get("subtotal").asText()).isEqualTo("2100.00");
        assertThat(order.get("serviceCharge").asText()).isEqualTo("210.00");
        assertThat(order.get("discountTotal").asText()).isEqualTo("0.00");
        assertThat(order.get("taxTotal").asText()).isEqualTo("0.00");
        assertThat(order.get("total").asText()).isEqualTo("2310.00");
        assertThat(order.get("version").asInt()).isGreaterThan(0);

        // The snapshot survives a menu price change and a rename.
        JsonNode menuItem = body(doGet(owner, "/menu-items/" + burger));
        doPut(owner, "/menu-items/" + burger, Map.of("code", "BURGER", "name", "Mega Burger", "categoryId", categoryId, "stationId", stationIds.get(1),
                "localPrice", "1500.00", "foreignPrice", "1800.00", "active", true, "modifierGroupIds",
                List.of(menuItem.at("/modifierGroups/0/id").asText(), menuItem.at("/modifierGroups/1/id").asText()),
                "version", menuItem.get("version").asInt())).andExpect(status().isOk());
        JsonNode again = reload(cashier, order);
        assertThat(again.at("/lines/0/name").asText()).isEqualTo("Burger");
        assertThat(again.at("/lines/0/unitPrice").asText()).isEqualTo("900.00");
        assertThat(again).isEqualTo(order);
    }

    @Test
    void P1_ORD_04_requiredModifierGroup_isEnforced_422NamesTheGroup() throws Exception {
        JsonNode order = dineIn(cashier, table("A2"));
        addLine(cashier, order, Map.of("menuItemId", burger, "qty", 1)).andExpect(fieldError("modifierOptionIds"))
                .andExpect(jsonPath("$.fieldErrors[0].message").value("Choose an option for Spice"));
        addLine(cashier, order, Map.of("menuItemId", burger, "qty", 1, "modifierOptionIds", List.of(mild, hot)))
                .andExpect(jsonPath("$.fieldErrors[0].message").value("Choose at most 1 options for Spice"));
        addLine(cashier, order, Map.of("menuItemId", burger, "qty", 1, "modifierOptionIds", List.of(mild, cheese, egg, UUID.randomUUID())))
                .andExpect(fieldError("modifierOptionIds"));
        // an option of another item's group
        addLine(cashier, order, Map.of("menuItemId", rice, "qty", 1, "modifierOptionIds", List.of(cheese))).andExpect(fieldError("modifierOptionIds"));
        assertThat(reload(cashier, order).get("lines")).isEmpty();
    }

    @Test
    void P1_ORD_04_quantity_1to999_validationAndUnknownItem() throws Exception {
        JsonNode order = dineIn(cashier, table("A3"));
        addLine(cashier, order, Map.of("menuItemId", rice, "qty", 0)).andExpect(fieldError("qty"));
        addLine(cashier, order, Map.of("menuItemId", rice, "qty", 1000)).andExpect(fieldError("qty"));
        addLine(cashier, order, Map.of("qty", 1)).andExpect(fieldError("menuItemId"));
        addLine(cashier, order, Map.of("menuItemId", UUID.randomUUID().toString(), "qty", 1)).andExpect(fieldError("menuItemId"));
        order = add(cashier, order, rice, 999);
        assertThat(order.at("/lines/0/lineAmount").asText()).isEqualTo("449550.00");
    }

    @Test
    void P1_MENU_06_unavailableItems_409_ITEM_UNAVAILABLE() throws Exception {
        JsonNode order = dineIn(cashier, table("A4"));
        // sold out
        doPut(owner, "/menu-items/" + rice + "/availability", Map.of("available", false)).andExpect(status().isOk());
        addLine(cashier, order, Map.of("menuItemId", rice, "qty", 1)).andExpect(problem(409, "ITEM_UNAVAILABLE"));
        doPut(owner, "/menu-items/" + rice + "/availability", Map.of("available", true)).andExpect(status().isOk());
        order = add(cashier, order, rice, 1);

        // inactive item
        JsonNode kottuItem = body(doGet(owner, "/menu-items/" + kottu));
        doPut(owner, "/menu-items/" + kottu, Map.of("code", "KOTTU", "name", "Kottu", "categoryId", categoryId, "stationId", stationIds.get(1),
                "localPrice", "800.00", "active", false, "version", kottuItem.get("version").asInt())).andExpect(status().isOk());
        addLine(cashier, order, Map.of("menuItemId", kottu, "qty", 1, "version", order.get("version").asInt()))
                .andExpect(problem(409, "ITEM_UNAVAILABLE"));

        // inactive category
        JsonNode category = body(doGet(owner, "/categories/" + categoryId));
        doPut(owner, "/categories/" + categoryId, Map.of("name", "Mains", "sortOrder", category.get("sortOrder").asInt(), "active", false,
                "version", category.get("version").asInt())).andExpect(status().isOk());
        addLine(cashier, order, Map.of("menuItemId", juice, "qty", 1)).andExpect(problem(409, "ITEM_UNAVAILABLE"));
    }

    @Test
    void P1_MENU_04_foreignOrder_usesForeignPrices_422WhenAnItemHasNone() throws Exception {
        JsonNode order = body(create(cashier, Map.of("orderType", "TAKEAWAY", "priceList", "FOREIGN", "takeaway", Map.of("tokenNo", "9")))
                .andExpect(status().isCreated()));
        order = add(cashier, order, rice, 1);
        assertThat(order.at("/lines/0/unitPrice").asText()).isEqualTo("600.00");
        addLine(cashier, order, Map.of("menuItemId", kottu, "qty", 1)).andExpect(fieldError("menuItemId"))
                .andExpect(jsonPath("$.fieldErrors[0].message").value("Kottu has no foreign price. Use the local price list or set a foreign price."));
    }

    @Test
    void P1_ORD_05_customItem_needsPermission_description_positivePrice_station() throws Exception {
        JsonNode order = dineIn(cashier, table("A5"));
        Map<String, Object> custom = Map.of("description", "Birthday cake cutting", "unitPrice", "500.00", "kitchenStationId", stationIds.get(2));
        JsonNode added = body(addLine(cashier, order, Map.of("customItem", custom, "qty", 2)).andExpect(status().isOk()));
        assertThat(added.at("/lines/0/name").asText()).isEqualTo("Birthday cake cutting");
        assertThat(added.at("/lines/0/custom").asBoolean()).isTrue();
        assertThat(added.at("/lines/0/lineAmount").asText()).isEqualTo("1000.00");
        assertThat(added.at("/lines/0/menuItemId").isMissingNode()).isTrue();

        addLine(cashier, added, Map.of("customItem", Map.of("description", "x", "unitPrice", "0.00", "kitchenStationId", stationIds.get(0)), "qty", 1))
                .andExpect(fieldError("customItem.unitPrice"));
        addLine(cashier, added, Map.of("customItem", Map.of("description", "x", "unitPrice", "10.00", "kitchenStationId", UUID.randomUUID().toString()), "qty", 1))
                .andExpect(fieldError("customItem.kitchenStationId"));
        addLine(cashier, added, Map.of("customItem", custom, "menuItemId", rice, "qty", 1)).andExpect(fieldError("menuItemId"));

        // a user without ORDER_CUSTOM_ITEM: take it away from the Receptionist role, then log in
        jdbc.update("DELETE FROM role_permission WHERE role_id = ?::uuid AND permission_id = (SELECT id FROM permission WHERE code = 'ORDER_CUSTOM_ITEM')",
                SystemRole.RECEPTIONIST.id().toString());
        Session reception = asRole(SystemRole.RECEPTIONIST);
        JsonNode receptionOrder = dineIn(reception, table("A6"));
        addLine(reception, receptionOrder, Map.of("customItem", custom, "qty", 1)).andExpect(forbidden());
        add(reception, receptionOrder, rice, 1);   // menu items are still fine
    }

    @Test
    void P1_ORD_04_updateLine_replacesQtyModifiersAndNote_onlyWhilePending() throws Exception {
        JsonNode order = dineIn(cashier, table("A7"));
        order = add(cashier, order, burger, 1, mild);
        String lineId = lineId(order, 0);

        Map<String, Object> change = new LinkedHashMap<>();
        change.put("qty", 3);
        change.put("modifierOptionIds", List.of(hot));
        change.put("note", "  No onions ");
        change.put("version", order.get("version").asInt());
        JsonNode changed = body(doPut(cashier, "/orders/" + id(order) + "/lines/" + lineId, change).andExpect(status().isOk()));
        assertThat(changed.at("/lines/0/qty").asInt()).isEqualTo(3);
        assertThat(changed.at("/lines/0/note").asText()).isEqualTo("No onions");
        assertThat(changed.at("/lines/0/modifiersTotal").asText()).isEqualTo("50.00");
        assertThat(changed.at("/lines/0/lineAmount").asText()).isEqualTo("2850.00");
        assertThat(changed.at("/lines/0/modifiers/0/name").asText()).isEqualTo("Hot");

        change.put("version", changed.get("version").asInt());
        change.put("modifierOptionIds", List.of());
        doPut(cashier, "/orders/" + id(order) + "/lines/" + lineId, change).andExpect(fieldError("modifierOptionIds"));
        doPut(cashier, "/orders/" + id(order) + "/lines/" + UUID.randomUUID(), change).andExpect(problem(404, "NOT_FOUND"));

        // after the send the line cannot be edited (409 LINE_NOT_EDITABLE)
        JsonNode sentOrder = sent(cashier, changed);
        change.put("version", sentOrder.get("version").asInt());
        change.put("modifierOptionIds", List.of(hot));
        doPut(cashier, "/orders/" + id(order) + "/lines/" + lineId, change).andExpect(problem(409, "LINE_NOT_EDITABLE"));
    }

    @Test
    void P1_CAN_01_removeLine_beforeSend_noApproval_lineStaysCancelled_totalsDrop_audited() throws Exception {
        JsonNode order = dineIn(cashier, table("A8"));
        order = add(cashier, order, rice, 2);
        order = add(cashier, order, juice, 1);
        assertThat(order.get("subtotal").asText()).isEqualTo("1200.00");

        JsonNode after = body(removeLine(cashier, order, lineId(order, 0)).andExpect(status().isOk()));
        assertThat(after.at("/lines/0/status").asText()).isEqualTo("CANCELLED");
        assertThat(after.get("lines")).hasSize(2);
        assertThat(after.get("subtotal").asText()).isEqualTo("300.00");
        doGet(owner, "/audit-log?action=LINE_CANCELLED&entityType=ORDER_LINE")
                .andExpect(jsonPath("$.items[0].user.username").value(cashier.username()))
                .andExpect(jsonPath("$.items[0].terminal.id").value(cashier.terminalId().toString()))
                .andExpect(jsonPath("$.items[0].before.name").value("Rice"));

        // a cancelled line cannot be removed again; the cancelled line is not sent
        removeLine(cashier, after, lineId(after, 0)).andExpect(problem(409, "LINE_NOT_EDITABLE"));
        JsonNode sentOrder = sent(cashier, after);
        assertThat(sentOrder.get("kots")).hasSize(1);
        assertThat(sentOrder.at("/kots/0/lines")).hasSize(1);
        // a sent line cannot be removed either (needs a manager in M1.4)
        removeLine(cashier, sentOrder, lineId(sentOrder, 1)).andExpect(problem(409, "LINE_NOT_EDITABLE"));
    }

    @Test
    void P1_ORD_09_staleVersion_409_VERSION_CONFLICT_onEveryEdit() throws Exception {
        JsonNode order = dineIn(cashier, table("A9"));
        JsonNode first = add(cashier, order, rice, 1);
        addLine(cashier, order, Map.of("menuItemId", juice, "qty", 1)).andExpect(problem(409, "VERSION_CONFLICT"));   // `order` is stale now
        doPost(cashier, "/orders/" + id(order) + "/hold", Map.of("version", order.get("version").asInt())).andExpect(problem(409, "VERSION_CONFLICT"));
        removeLine(cashier, order, lineId(first, 0)).andExpect(problem(409, "VERSION_CONFLICT"));
        doPost(cashier, "/orders/" + id(order) + "/lines", Map.of("menuItemId", juice, "qty", 1)).andExpect(fieldError("version"));
    }

    @Test
    void permissions_removeNeedsLineCancel_addNeedsOrderCreate_kitchenRiderInventoryHr_cannotTouchOrders() throws Exception {
        JsonNode order = dineIn(cashier, table("B1"));
        order = add(cashier, order, rice, 1);
        for (SystemRole role : List.of(SystemRole.KITCHEN, SystemRole.INVENTORY, SystemRole.HR)) {
            Session s = asRole(role);
            doGet(s, "/orders/" + id(order)).andExpect(forbidden());
            addLine(s, order, Map.of("menuItemId", rice, "qty", 1)).andExpect(forbidden());
            doPost(s, "/orders", Map.of("orderType", "DINE_IN")).andExpect(forbidden());
        }
    }
}
