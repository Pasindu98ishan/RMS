package com.santhula.rms.orders;

import static com.santhula.rms.support.ProblemMatchers.fieldError;
import static com.santhula.rms.support.ProblemMatchers.forbidden;
import static com.santhula.rms.support.ProblemMatchers.problem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhula.rms.auth.domain.SystemRole;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The price list change with its approval (P1-MENU-04, §3.11) and the session / role rules of every order
 * operation (ADR-008 §3, Q-M12-1, roles-permissions.md).
 */
class PriceListAndSecurityIT extends OrderTestSupport {

    private String managerUser;

    private Map<String, Object> change(JsonNode order, String list, Map<String, Object> approval) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("priceList", list);
        b.put("version", order.get("version").asInt());
        if (approval != null) {
            b.put("approval", approval);
        }
        return b;
    }

    private String manager() throws Exception {
        if (managerUser == null) {
            managerUser = createUser(owner, SystemRole.MANAGER, "1234");
        }
        return managerUser;
    }

    // ------------------------------------------------------------------ price list

    @Test
    void P1_MENU_04_beforeSend_freeChange_repricesEveryLine_customLinesKeepTheirPrice_modifiersStay() throws Exception {
        JsonNode order = add(cashier, dineIn(cashier, table("P1")), rice, 2);
        order = add(cashier, order, burger, 1, hot);
        order = body(addLine(cashier, order, Map.of("customItem", Map.of("description", "Cake", "unitPrice", "500.00", "kitchenStationId", stationIds.get(2)),
                "qty", 1)).andExpect(status().isOk()));
        assertThat(order.get("subtotal").asText()).isEqualTo("2350.00");   // 900 + 950 + 500

        JsonNode foreign = body(doPost(cashier, "/orders/" + id(order) + "/price-list", change(order, "FOREIGN", null)).andExpect(status().isOk()));
        assertThat(foreign.get("priceList").asText()).isEqualTo("FOREIGN");
        assertThat(foreign.at("/lines/0/unitPrice").asText()).isEqualTo("600.00");
        assertThat(foreign.at("/lines/1/unitPrice").asText()).isEqualTo("1100.00");
        assertThat(foreign.at("/lines/1/modifiersTotal").asText()).isEqualTo("50.00");
        assertThat(foreign.at("/lines/2/unitPrice").asText()).isEqualTo("500.00");
        assertThat(foreign.get("subtotal").asText()).isEqualTo("2850.00");   // 1200 + 1150 + 500 (the custom line keeps its price)
        doGet(owner, "/audit-log?entityType=ORDER&entityId=" + id(order) + "&action=UPDATE")
                .andExpect(jsonPath("$.items[0].before.priceList").value("LOCAL")).andExpect(jsonPath("$.items[0].after.priceList").value("FOREIGN"));

        JsonNode local = body(doPost(cashier, "/orders/" + id(order) + "/price-list", change(foreign, "LOCAL", null)).andExpect(status().isOk()));
        assertThat(local.get("subtotal").asText()).isEqualTo("2350.00");
        // the same list again changes nothing
        JsonNode same = body(doPost(cashier, "/orders/" + id(order) + "/price-list", change(local, "LOCAL", null)).andExpect(status().isOk()));
        assertThat(same.get("version").asInt()).isEqualTo(local.get("version").asInt());
    }

    @Test
    void P1_MENU_04_toForeign_422WhenAnItemHasNoForeignPrice_nothingChanges() throws Exception {
        JsonNode order = add(cashier, add(cashier, dineIn(cashier, table("P2")), rice, 1), kottu, 1);
        doPost(cashier, "/orders/" + id(order) + "/price-list", change(order, "FOREIGN", null)).andExpect(fieldError("priceList"))
                .andExpect(jsonPath("$.fieldErrors[0].message").value("Kottu has no foreign price. Use the local price list or set a foreign price."));
        JsonNode unchanged = reload(cashier, order);
        assertThat(unchanged.get("priceList").asText()).isEqualTo("LOCAL");
        assertThat(unchanged.get("version").asInt()).isEqualTo(order.get("version").asInt());
    }

    @Test
    void P1_MENU_04_afterSend_needsApprovalOfAUserWithTheChangePermission_audited_withTheApprover() throws Exception {
        String mgr = manager();
        JsonNode order = sent(cashier, add(cashier, dineIn(cashier, table("P3")), rice, 1));

        doPost(cashier, "/orders/" + id(order) + "/price-list", change(order, "FOREIGN", null)).andExpect(problem(403, "APPROVAL_REQUIRED"));
        doPost(cashier, "/orders/" + id(order) + "/price-list", change(order, "FOREIGN", Map.of("approverUsername", mgr, "pin", "9999")))
                .andExpect(problem(403, "APPROVAL_INVALID"));
        // a cashier's PIN approves nothing
        String otherCashier = createUser(owner, SystemRole.CASHIER, "1234");
        doPost(cashier, "/orders/" + id(order) + "/price-list", change(order, "FOREIGN", Map.of("approverUsername", otherCashier, "pin", "1234")))
                .andExpect(problem(403, "APPROVAL_INVALID"));
        assertThat(reload(cashier, order).get("priceList").asText()).isEqualTo("LOCAL");

        Map<String, Object> approval = Map.of("approverUsername", mgr, "pin", "1234");
        Map<String, Object> request = change(order, "FOREIGN", approval);
        request.put("reason", "Foreign guest at the table");
        JsonNode changed = body(doPost(cashier, "/orders/" + id(order) + "/price-list", request).andExpect(status().isOk()));
        assertThat(changed.get("priceList").asText()).isEqualTo("FOREIGN");
        assertThat(changed.at("/lines/0/unitPrice").asText()).isEqualTo("600.00");
        assertThat(changed.at("/lines/0/status").asText()).isEqualTo("SENT");   // sent lines are re-priced too
        doGet(owner, "/audit-log?entityType=ORDER&entityId=" + id(order) + "&action=UPDATE")
                .andExpect(jsonPath("$.items[0].approver.username").value(mgr))
                .andExpect(jsonPath("$.items[0].reason").value("Foreign guest at the table"))
                .andExpect(jsonPath("$.items[0].before.priceList").value("LOCAL"));
    }

    // ------------------------------------------------------------------ Q-M12-1, roles

    @Test
    void Q_M12_1_reception_createsDineInOnly_andOnlyDineInOrdersAreEditable() throws Exception {
        Session reception = asRole(SystemRole.RECEPTIONIST);
        JsonNode dine = dineIn(reception, table("R1"));
        add(reception, dine, rice, 1);
        create(reception, Map.of("orderType", "TAKEAWAY", "takeaway", Map.of("tokenNo", "1"))).andExpect(forbidden());
        create(reception, Map.of("orderType", "DELIVERY", "customerId", customer("Nimali", "ACTIVE"),
                "delivery", Map.of("address", "x", "deliveryAreaId", deliveryArea("100.00")))).andExpect(forbidden());
        create(reception, Map.of("orderType", "CREDIT", "serviceMode", "TAKEAWAY", "customerId", customer("Kasun", "ACTIVE"))).andExpect(forbidden());
        // Manager and Cashier create every type
        Session manager = asRole(SystemRole.MANAGER);
        create(manager, Map.of("orderType", "TAKEAWAY", "takeaway", Map.of("tokenNo", "2"))).andExpect(status().isCreated());
        takeaway(cashier);
    }

    @Test
    void ADR008_everyOrderOperation_refusesAPersonalSession_with_TERMINAL_REQUIRED() throws Exception {
        String t = table("S1");
        JsonNode order = add(cashier, dineIn(cashier, t), rice, 1);
        String oid = id(order);
        String lid = lineId(order, 0);
        Session personal = loginPersonal(OWNER, OWNER_PASSWORD);   // the owner holds every permission: only the session kind is missing
        String key = UUID.randomUUID().toString();

        List<MockHttpServletRequestBuilder> calls = new ArrayList<>();
        calls.add(get(API + "/orders"));
        calls.add(post(API + "/orders").header("Idempotency-Key", key));
        calls.add(get(API + "/orders/" + oid));
        calls.add(put(API + "/orders/" + oid));
        calls.add(post(API + "/orders/" + oid + "/lines"));
        calls.add(put(API + "/orders/" + oid + "/lines/" + lid));
        calls.add(delete(API + "/orders/" + oid + "/lines/" + lid).param("version", "0"));
        calls.add(post(API + "/orders/" + oid + "/price-list"));
        calls.add(post(API + "/orders/" + oid + "/send").header("Idempotency-Key", key));
        calls.add(post(API + "/orders/" + oid + "/served"));
        calls.add(post(API + "/orders/" + oid + "/hold"));
        calls.add(post(API + "/orders/" + oid + "/recall"));
        calls.add(post(API + "/orders/" + oid + "/move"));
        calls.add(post(API + "/orders/" + oid + "/merge"));
        calls.add(post(API + "/orders/" + oid + "/split").header("Idempotency-Key", key));
        calls.add(post(API + "/orders/" + oid + "/rider"));
        calls.add(post(API + "/orders/" + oid + "/picked-up"));
        calls.add(post(API + "/orders/" + oid + "/delivered"));
        calls.add(get(API + "/tables/status"));
        assertThat(calls).hasSize(19);
        for (MockHttpServletRequestBuilder call : calls) {
            perform(personal, call, Map.of("version", 0)).andExpect(problem(403, "TERMINAL_REQUIRED"));
        }
        // customers and riders are admin screens: they work in a personal session
        doGet(personal, "/customers").andExpect(status().isOk());
        doGet(personal, "/riders").andExpect(status().isOk());
        assertThat(patch(API + "/x")).isNotNull();
    }

    @Test
    void RBAC_orderOperations_areRefusedToKitchenRiderInventoryHr_andWithoutAToken_401() throws Exception {
        JsonNode order = add(cashier, dineIn(cashier, table("S2")), rice, 1);
        for (SystemRole role : List.of(SystemRole.KITCHEN, SystemRole.RIDER, SystemRole.INVENTORY, SystemRole.HR)) {
            Session s = asRole(role);
            doGet(s, "/orders").andExpect(forbidden());
            doGet(s, "/orders/" + id(order)).andExpect(forbidden());
            doGet(s, "/tables/status").andExpect(forbidden());
            action(s, order, "hold").andExpect(forbidden());
            action(s, order, "served").andExpect(forbidden());
            doPost(s, "/orders/" + id(order) + "/move", Map.of("tableId", UUID.randomUUID().toString(), "version", 0)).andExpect(forbidden());
        }
        perform(null, get(API + "/orders"), null).andExpect(status().isUnauthorized());
    }

    @Test
    void RBAC_theTerminalHeaderIsRequiredOnOrderCalls_403_TERMINAL_MISMATCH() throws Exception {
        mvc.perform(get(API + "/orders").header("Authorization", "Bearer " + cashier.accessToken()))
                .andExpect(problem(403, "TERMINAL_MISMATCH"));
    }
}
