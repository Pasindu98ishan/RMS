package com.santhula.rms.orders;

import static com.santhula.rms.support.ProblemMatchers.fieldError;
import static com.santhula.rms.support.ProblemMatchers.forbidden;
import static com.santhula.rms.support.ProblemMatchers.problem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhula.rms.auth.domain.SystemRole;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

/** Delivery dispatch (P1-DEL-02/03, §3.7), credit orders (P1-CRD-01, §3.8) and the customer / rider lists. */
class DeliveryAndCreditIT extends OrderTestSupport {

    private ResultActions assign(Session s, JsonNode order, String riderId) throws Exception {
        return doPost(s, "/orders/" + id(order) + "/rider", Map.of("riderId", riderId, "version", order.get("version").asInt()));
    }

    private JsonNode sentDelivery() throws Exception {
        return sent(cashier, add(cashier, delivery(cashier), rice, 1));
    }

    // ------------------------------------------------------------------ dispatch

    @Test
    void P1_DEL_03_dispatch_assignWhileCooking_assignedOnlyOnceReady_pickedUp_delivered() throws Exception {
        JsonNode order = sentDelivery();
        assertThat(order.get("status").asText()).isEqualTo("SENT_TO_KITCHEN");
        assertThat(actions(order)).contains("ASSIGN_RIDER").doesNotContain("MARK_PICKED_UP", "MARK_DELIVERED");
        assertThat(order.at("/delivery/deliveryFee").asText()).isEqualTo("150.00");
        assertThat(order.get("total").asText()).isEqualTo("600.00");   // 450 + the 150.00 fee

        String ruwan = rider("Ruwan");
        order = body(assign(cashier, order, ruwan).andExpect(status().isOk()));
        assertThat(order.at("/delivery/rider/name").asText()).isEqualTo("Ruwan");
        assertThat(order.get("status").asText()).isEqualTo("SENT_TO_KITCHEN");   // food is not ready yet
        action(cashier, order, "picked-up").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        action(cashier, order, "delivered").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));

        forceStatus(order, "PREPARING");   // the kitchen screen sets this from M1.3
        order = reload(cashier, order);
        assertThat(actions(order)).contains("ASSIGN_RIDER").doesNotContain("MARK_PICKED_UP");

        forceStatus(order, "READY");
        order = reload(cashier, order);
        assertThat(actions(order)).contains("ASSIGN_RIDER", "MARK_PICKED_UP");
        order = body(assign(cashier, order, rider("Saman")).andExpect(status().isOk()));   // replaced while READY: ASSIGNED
        assertThat(order.get("status").asText()).isEqualTo("ASSIGNED");
        assertThat(order.at("/delivery/rider/name").asText()).isEqualTo("Saman");
        doGet(owner, "/audit-log?entityType=ORDER&entityId=" + id(order) + "&action=UPDATE")
                .andExpect(jsonPath("$.items[0].reason").value("Rider assigned")).andExpect(jsonPath("$.items[0].after.riderName").value("Saman"));

        order = body(action(cashier, order, "picked-up").andExpect(status().isOk()));
        assertThat(order.get("status").asText()).isEqualTo("PICKED_UP");
        assertThat(actions(order)).containsExactly("MARK_DELIVERED");
        assign(cashier, order, ruwan).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        order = body(action(cashier, order, "delivered").andExpect(status().isOk()));
        assertThat(order.get("status").asText()).isEqualTo("DELIVERED");
        assertThat(actions(order)).isEmpty();
        action(cashier, order, "delivered").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        assertThat(jdbc.queryForList("SELECT to_status FROM order_status_history WHERE order_id = ?::uuid ORDER BY at, to_status", String.class, id(order)))
                .contains("OPEN", "SENT_TO_KITCHEN", "ASSIGNED", "PICKED_UP", "DELIVERED");
    }

    @Test
    void P1_DEL_03_pickedUp_needsARider_readyWithoutARider_409() throws Exception {
        JsonNode order = sentDelivery();
        forceStatus(order, "READY");
        order = reload(cashier, order);
        assertThat(actions(order)).doesNotContain("MARK_PICKED_UP");
        action(cashier, order, "picked-up").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"))
                .andExpect(jsonPath("$.detail").value("Assign a rider before the order is picked up."));
    }

    @Test
    void P1_DEL_02_assignRider_rules_unknownInactive_dineInOrder_openOrder_permission() throws Exception {
        JsonNode open = delivery(cashier);
        String ruwan = rider("Ruwan");
        assign(cashier, open, ruwan).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));   // not sent yet

        JsonNode order = sentDelivery();
        assign(cashier, order, UUID.randomUUID().toString()).andExpect(fieldError("riderId"));
        JsonNode riderRow = body(doGet(owner, "/riders").andExpect(status().isOk())).get(0);
        doPut(owner, "/riders/" + riderRow.get("id").asText(), Map.of("name", "Ruwan", "phone", riderRow.get("phone").asText(), "active", false,
                "version", riderRow.get("version").asInt())).andExpect(status().isOk());
        assign(cashier, order, ruwan).andExpect(fieldError("riderId"));

        JsonNode dine = add(cashier, dineIn(cashier, table("M1")), rice, 1);
        assign(cashier, dine, rider("Saman")).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        assign(asRole(SystemRole.RECEPTIONIST), order, rider("Kamal")).andExpect(forbidden());   // reception has no DELIVERY_MANAGE
    }

    // ------------------------------------------------------------------ credit

    @Test
    void P1_CRD_01_creditOrder_followsItsServiceModeAndNeedsAnActiveCustomer() throws Exception {
        String active = customer("Nimali", "ACTIVE");
        String blocked = customer("Sunil", "BLOCKED");
        JsonNode dine = body(create(cashier, Map.of("orderType", "CREDIT", "serviceMode", "DINE_IN", "customerId", active,
                "dineIn", Map.of("tableId", table("N1"), "guests", 3))).andExpect(status().isCreated()));
        assertThat(dine.get("orderType").asText()).isEqualTo("CREDIT");
        assertThat(dine.get("serviceMode").asText()).isEqualTo("DINE_IN");
        assertThat(dine.at("/customer/name").asText()).isEqualTo("Nimali");
        dine = sent(cashier, add(cashier, dine, rice, 1));   // dine-in rules: sending is fine
        assertThat(dine.get("status").asText()).isEqualTo("SENT_TO_KITCHEN");
        assertThat(actions(dine)).contains("MARK_SERVED", "MOVE_TABLE");

        JsonNode tk = body(create(cashier, Map.of("orderType", "CREDIT", "serviceMode", "TAKEAWAY", "customerId", active))
                .andExpect(status().isCreated()));
        send(cashier, add(cashier, tk, rice, 1)).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));   // takeaway rules

        create(cashier, Map.of("orderType", "CREDIT", "serviceMode", "TAKEAWAY", "customerId", blocked)).andExpect(problem(409, "CUSTOMER_BLOCKED"));
        // blocking a customer later: their open order can still be edited, but a changed customer must be active
        JsonNode other = body(create(cashier, Map.of("orderType", "CREDIT", "serviceMode", "TAKEAWAY", "customerId", active)).andExpect(status().isCreated()));
        doPut(cashier, "/orders/" + id(other), Map.of("customerId", blocked, "version", other.get("version").asInt())).andExpect(problem(409, "CUSTOMER_BLOCKED"));
        doPut(cashier, "/orders/" + id(other), Map.of("version", other.get("version").asInt())).andExpect(fieldError("customerId"));
    }

    @Test
    void BUG_1_011_P1_CRD_01_P1_TKW_01_CR1_creditTakeaway_getsAToken_nameOptional_neverADatabaseError() throws Exception {
        String active = customer("Nimali", "ACTIVE");
        // an empty takeaway object (or none, or blanks) is fine: the customer record gives the name, the server the token
        int token = 0;
        for (Map<String, Object> takeaway : java.util.List.<Map<String, Object>>of(Map.of(), Map.of("takeawayName", "  "))) {
            JsonNode order = body(create(cashier, Map.of("orderType", "CREDIT", "serviceMode", "TAKEAWAY", "customerId", active,
                    "takeaway", takeaway)).andExpect(status().isCreated()));
            assertThat(order.get("serviceMode").asText()).isEqualTo("TAKEAWAY");
            assertThat(order.at("/customer/name").asText()).isEqualTo("Nimali");
            assertThat(order.at("/takeaway/tokenNo").asText()).isEqualTo(String.valueOf(++token));
            assertThat(order.at("/takeaway/takeawayName").isMissingNode()).isTrue();
        }
        JsonNode none = body(create(cashier, Map.of("orderType", "CREDIT", "serviceMode", "TAKEAWAY", "customerId", active))
                .andExpect(status().isCreated()));
        assertThat(none.at("/takeaway/tokenNo").asText()).isEqualTo("3");

        // header update: the name can be added and removed again; the token never changes
        JsonNode withName = body(doPut(cashier, "/orders/" + id(none), Map.of("customerId", active, "takeaway", Map.of("takeawayName", "Sunil"),
                "version", none.get("version").asInt())).andExpect(status().isOk()));
        assertThat(withName.at("/takeaway/takeawayName").asText()).isEqualTo("Sunil");
        assertThat(withName.at("/takeaway/tokenNo").asText()).isEqualTo("3");
        JsonNode cleared = body(doPut(cashier, "/orders/" + id(none), Map.of("customerId", active, "takeaway", Map.of(),
                "version", withName.get("version").asInt())).andExpect(status().isOk()));
        assertThat(cleared.at("/takeaway/takeawayName").isMissingNode()).isTrue();
        assertThat(cleared.at("/takeaway/tokenNo").asText()).isEqualTo("3");

        // a plain takeaway order needs neither (CR-1): created with the next token
        create(cashier, Map.of("orderType", "TAKEAWAY", "takeaway", Map.of())).andExpect(jsonPath("$.takeaway.tokenNo").value("4"));
        create(cashier, Map.of("orderType", "TAKEAWAY")).andExpect(jsonPath("$.takeaway.tokenNo").value("5"));
    }

    // ------------------------------------------------------------------ customers

    @Test
    void P1_ORD_08_customers_lookupByPhone_quickCreate_update_block_duplicatePhone_audited() throws Exception {
        JsonNode created = body(doPost(owner, "/customers", Map.of("name", "  Nimali Silva ", "phone", "077 123-4567", "address", "12 Temple Road",
                "company", "Silva Traders")).andExpect(status().isCreated()));
        assertThat(created.get("phone").asText()).isEqualTo("0771234567");
        assertThat(created.get("name").asText()).isEqualTo("Nimali Silva");
        assertThat(created.get("creditStatus").asText()).isEqualTo("ACTIVE");
        String id = created.get("id").asText();

        doGet(owner, "/customers?phone=0771234567").andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].id").value(id));
        doGet(owner, "/customers?phone=077-123 4567").andExpect(jsonPath("$.totalItems").value(1));   // spaces and dashes ignored
        doGet(owner, "/customers?phone=0770000000").andExpect(jsonPath("$.totalItems").value(0));        // new phone: quick-create
        doGet(owner, "/customers?q=silva").andExpect(jsonPath("$.totalItems").value(1));
        doGet(owner, "/customers?q=1234").andExpect(jsonPath("$.totalItems").value(1));
        doGet(owner, "/customers/" + id).andExpect(status().isOk()).andExpect(jsonPath("$.company").value("Silva Traders"));
        doGet(owner, "/customers/" + UUID.randomUUID()).andExpect(problem(404, "NOT_FOUND"));

        doPost(owner, "/customers", Map.of("name", "Other", "phone", "0771234567", "address", "x")).andExpect(problem(409, "CUSTOMER_PHONE_TAKEN"));
        doPost(owner, "/customers", Map.of("name", "Other", "phone", "abc", "address", "x")).andExpect(fieldError("phone"));
        doPost(owner, "/customers", Map.of("name", " ", "phone", "0771234560", "address", "x")).andExpect(fieldError("name"));
        doPost(owner, "/customers", Map.of("phone", "0771234560", "address", "x")).andExpect(fieldError("name"));

        JsonNode updated = body(doPut(owner, "/customers/" + id, Map.of("name", "Nimali S", "phone", "0771234567", "address", "New address",
                "creditStatus", "BLOCKED", "version", created.get("version").asInt())).andExpect(status().isOk()));
        assertThat(updated.get("creditStatus").asText()).isEqualTo("BLOCKED");
        assertThat(updated.has("company")).isFalse();   // left out = cleared
        doGet(owner, "/customers?creditStatus=BLOCKED").andExpect(jsonPath("$.totalItems").value(1));
        doPut(owner, "/customers/" + id, Map.of("name", "x", "phone", "0771234567", "address", "x", "creditStatus", "ACTIVE", "version", 0))
                .andExpect(problem(409, "VERSION_CONFLICT"));
        doGet(owner, "/audit-log?entityType=CUSTOMER&entityId=" + id + "&action=UPDATE")
                .andExpect(jsonPath("$.items[0].before.creditStatus").value("ACTIVE")).andExpect(jsonPath("$.items[0].after.creditStatus").value("BLOCKED"));
        doGet(owner, "/audit-log?entityType=CUSTOMER&entityId=" + id + "&action=CREATE").andExpect(jsonPath("$.totalItems").value(1));

        // a phone already used by another customer cannot be taken on update
        JsonNode second = body(doPost(owner, "/customers", Map.of("name", "B", "phone", "0779999999", "address", "x")).andExpect(status().isCreated()));
        doPut(owner, "/customers/" + second.get("id").asText(), Map.of("name", "B", "phone", "0771234567", "address", "x", "creditStatus", "ACTIVE",
                "version", second.get("version").asInt())).andExpect(problem(409, "CUSTOMER_PHONE_TAKEN"));

        // permission: the cashier looks customers up (CUSTOMER_MANAGE); kitchen, rider, inventory and HR do not
        doGet(cashier, "/customers?phone=0771234567").andExpect(status().isOk());
        for (SystemRole role : java.util.List.of(SystemRole.KITCHEN, SystemRole.RIDER, SystemRole.INVENTORY, SystemRole.HR)) {
            doGet(asRole(role), "/customers").andExpect(forbidden());
        }
    }

    // ------------------------------------------------------------------ riders

    @Test
    void P1_DEL_02_riderList_create_update_deactivate_duplicateActivePhone_permissions() throws Exception {
        JsonNode ruwan = body(doPost(owner, "/riders", Map.of("name", "Ruwan", "phone", "071-100 0001")).andExpect(status().isCreated()));
        assertThat(ruwan.get("phone").asText()).isEqualTo("0711000001");
        assertThat(ruwan.get("active").asBoolean()).isTrue();
        doPost(owner, "/riders", Map.of("name", "Dup", "phone", "0711000001")).andExpect(problem(409, "RIDER_PHONE_TAKEN"));
        doPost(owner, "/riders", Map.of("name", "", "phone", "0711000009")).andExpect(fieldError("name"));
        doPost(owner, "/riders", Map.of("name", "Bad", "phone", "12")).andExpect(fieldError("phone"));

        JsonNode off = body(doPut(owner, "/riders/" + ruwan.get("id").asText(), Map.of("name", "Ruwan", "phone", "0711000001", "active", false,
                "version", ruwan.get("version").asInt())).andExpect(status().isOk()));
        assertThat(off.get("active").asBoolean()).isFalse();
        doPost(owner, "/riders", Map.of("name", "New Ruwan", "phone", "0711000001")).andExpect(status().isCreated());   // the phone of an inactive rider is free
        doPut(owner, "/riders/" + ruwan.get("id").asText(), Map.of("name", "Ruwan", "phone", "0711000001", "active", true,
                "version", off.get("version").asInt())).andExpect(problem(409, "RIDER_PHONE_TAKEN"));
        doPut(owner, "/riders/" + ruwan.get("id").asText(), Map.of("name", "Ruwan", "phone", "0711000001", "active", false, "version", 0))
                .andExpect(problem(409, "VERSION_CONFLICT"));
        doPut(owner, "/riders/" + UUID.randomUUID(), Map.of("name", "x", "phone", "0711000077", "active", true, "version", 0)).andExpect(problem(404, "NOT_FOUND"));

        doGet(owner, "/riders").andExpect(jsonPath("$.length()").value(2));
        doGet(owner, "/riders?active=true").andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].name").value("New Ruwan"));
        doGet(cashier, "/riders?active=true").andExpect(status().isOk());                 // ORDER_VIEW: the rider picker
        doPost(cashier, "/riders", Map.of("name", "X", "phone", "0711000055")).andExpect(forbidden());   // RIDER_LIST_MANAGE: Owner only
        doGet(asRole(SystemRole.KITCHEN), "/riders").andExpect(forbidden());
        doGet(owner, "/audit-log?entityType=RIDER&action=UPDATE").andExpect(jsonPath("$.totalItems").value(1));
    }
}
