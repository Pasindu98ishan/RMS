package com.santhula.rms.orders;

import static com.santhula.rms.support.ProblemMatchers.fieldError;
import static com.santhula.rms.support.ProblemMatchers.forbidden;
import static com.santhula.rms.support.ProblemMatchers.problem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhula.rms.auth.domain.SystemRole;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

/** Move, merge, split and the live table status (P1-DIN-04, P1-DIN-05; m1.2-scope.md §3.12). */
class TableOpsIT extends OrderTestSupport {

    private ResultActions move(Session s, JsonNode order, String tableId) throws Exception {
        return doPost(s, "/orders/" + id(order) + "/move", Map.of("tableId", tableId, "version", order.get("version").asInt()));
    }

    private ResultActions merge(Session s, JsonNode source, JsonNode target) throws Exception {
        return doPost(s, "/orders/" + id(source) + "/merge", Map.of("targetOrderId", id(target), "version", source.get("version").asInt(),
                "targetVersion", target.get("version").asInt()));
    }

    private ResultActions split(Session s, JsonNode order, List<String> lineIds, String tableId, UUID key) throws Exception {
        return perform(s, post(API + "/orders/" + id(order) + "/split").header("Idempotency-Key", key.toString()),
                Map.of("lineIds", lineIds, "tableId", tableId, "guests", 2, "version", order.get("version").asInt()));
    }

    private static BigDecimal money(JsonNode node, String field) {
        return new BigDecimal(node.get(field).asText());
    }

    // ------------------------------------------------------------------ move

    @Test
    void P1_DIN_05_move_toAFreeTable_freesTheOldOne_occupiedTargetIs409_audited() throws Exception {
        String t1 = table("H1");
        String t2 = table("H2");
        String t3 = table("H3");
        JsonNode a = add(cashier, dineIn(cashier, t1), rice, 1);
        JsonNode b = dineIn(cashier, t2);

        move(cashier, a, t2).andExpect(problem(409, "TABLE_OCCUPIED"));
        move(cashier, a, t1).andExpect(fieldError("tableId"));
        move(cashier, a, UUID.randomUUID().toString()).andExpect(fieldError("tableId"));

        JsonNode moved = body(move(cashier, a, t3).andExpect(status().isOk()));
        assertThat(moved.at("/dineIn/tableId").asText()).isEqualTo(t3);
        assertThat(moved.at("/dineIn/tableNumber").asText()).isEqualTo("H3");
        assertThat(moved.get("lines")).hasSize(1);
        dineIn(cashier, t1);   // the old table is free again
        doGet(owner, "/audit-log?entityType=ORDER&action=UPDATE&entityId=" + id(a))
                .andExpect(jsonPath("$.items[0].reason").value("Moved from table H1 to table H3"))
                .andExpect(jsonPath("$.items[0].before.tableId").value(t1)).andExpect(jsonPath("$.items[0].after.tableId").value(t3));
        assertThat(b).isNotNull();
    }

    @Test
    void P1_DIN_05_move_isRefusedOnATakeawayOrder_409_andForReceptionWithoutTableOps_403() throws Exception {
        JsonNode tk = takeaway(cashier);
        move(cashier, tk, table("H4")).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        jdbc.update("DELETE FROM role_permission WHERE role_id = ?::uuid AND permission_id = (SELECT id FROM permission WHERE code = 'ORDER_TABLE_OPS')",
                SystemRole.RECEPTIONIST.id().toString());
        Session reception = asRole(SystemRole.RECEPTIONIST);
        JsonNode order = dineIn(reception, table("H5"));
        move(reception, order, table("H6")).andExpect(forbidden());
    }

    // ------------------------------------------------------------------ merge

    @Test
    void P1_DIN_05_merge_movesTheLines_sourceIsMerged_totalsAndKotHistoryAreKept() throws Exception {
        jdbc.update("UPDATE service_charge_rule SET rate = 10.00 WHERE order_type = 'DINE_IN'");
        String t1 = table("J1");
        String t2 = table("J2");
        JsonNode source = sent(cashier, add(cashier, add(cashier, dineIn(cashier, t1), rice, 2), burger, 1, mild));   // 1800 + 900
        source = add(cashier, source, juice, 1);                                                                         // pending line
        JsonNode target = add(cashier, dineIn(cashier, t2), kottu, 1);
        BigDecimal sumBefore = money(source, "total").add(money(target, "total"));
        assertThat(source.get("kots")).hasSize(2);

        JsonNode merged = body(merge(cashier, source, target).andExpect(status().isOk()));
        assertThat(merged.get("id").asText()).isEqualTo(id(target));
        assertThat(merged.get("lines")).hasSize(4);
        assertThat(merged.get("subtotal").asText()).isEqualTo("2900.00");   // kottu 800 + rice 900 + burger 900 + juice 300
        JsonNode sourceAfter = reload(cashier, source);
        assertThat(sourceAfter.get("status").asText()).isEqualTo("MERGED");
        assertThat(sourceAfter.get("mergedIntoOrderId").asText()).isEqualTo(id(target));
        assertThat(sourceAfter.get("kots")).hasSize(2);                        // KOT history stays with the source
        assertThat(sourceAfter.get("kots").at("/0/lines/0/name").asText()).isNotEmpty();
        assertThat(actions(sourceAfter)).isEmpty();
        assertThat(money(sourceAfter, "total")).isEqualByComparingTo("0.00");
        assertThat(money(merged, "total")).isEqualByComparingTo(sumBefore);   // nothing lost, nothing added
        assertThat(merged.get("status").asText()).isEqualTo("SENT_TO_KITCHEN");   // it now has sent items
        // sent lines keep their status, the pending one is still pending and can still be sent from the target
        assertThat(merged.get("lines").findValuesAsText("status")).containsExactlyInAnyOrder("PENDING", "SENT", "SENT", "PENDING");
        assertThat(merged.get("lines").findValuesAsText("lineNo")).containsExactly("1", "2", "3", "4");

        // the source's table is free, the source is out of the live list
        dineIn(cashier, t1);
        assertThat(body(doGet(cashier, "/orders?tableId=" + t1)).get("items")).hasSize(1);   // only the new order (merged is final)
        JsonNode resent = sent(cashier, merged);
        assertThat(resent.get("kots")).hasSize(2);   // the pending lines (kottu, juice) go on new KOTs of the target
        doGet(owner, "/audit-log?entityType=ORDER&entityId=" + id(source) + "&action=UPDATE")
                .andExpect(jsonPath("$.items[0].reason").value("Merged into order " + target.get("orderNo").asInt()));
    }

    @Test
    void P1_DIN_05_merge_rules_409() throws Exception {
        JsonNode a = add(cashier, dineIn(cashier, table("J3")), rice, 1);
        JsonNode foreign = body(create(cashier, Map.of("orderType", "DINE_IN", "priceList", "FOREIGN",
                "dineIn", Map.of("tableId", table("J4"), "guests", 1))).andExpect(status().isCreated()));
        merge(cashier, a, foreign).andExpect(problem(409, "PRICE_LIST_MISMATCH"));
        merge(cashier, a, a).andExpect(fieldError("targetOrderId"));
        merge(cashier, a, takeaway(cashier)).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));

        JsonNode b = dineIn(cashier, table("J5"));
        doPost(cashier, "/orders/" + id(a) + "/merge", Map.of("targetOrderId", id(b), "version", a.get("version").asInt(), "targetVersion", 99))
                .andExpect(problem(409, "VERSION_CONFLICT"));
        merge(cashier, a, json.createObjectNode().put("id", UUID.randomUUID().toString()).put("version", 0)).andExpect(problem(404, "NOT_FOUND"));

        // a merged order cannot be merged again
        JsonNode merged = body(merge(cashier, a, b).andExpect(status().isOk()));
        JsonNode source = reload(cashier, a);
        merge(cashier, source, merged).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
    }

    @Test
    void Q47_everyEditOnAMergedOrder_is409_ILLEGAL_STATUS_TRANSITION() throws Exception {
        JsonNode a = add(cashier, dineIn(cashier, table("J10")), rice, 1);
        JsonNode b = dineIn(cashier, table("J11"));
        String movedLine = lineId(a, 0);
        merge(cashier, a, b).andExpect(status().isOk());
        JsonNode merged = reload(cashier, a);
        addLine(cashier, merged, Map.of("menuItemId", juice, "qty", 1)).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        doPut(cashier, "/orders/" + id(merged) + "/lines/" + movedLine, Map.of("qty", 2, "version", merged.get("version").asInt()))
                .andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        removeLine(cashier, merged, movedLine).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        doPut(cashier, "/orders/" + id(merged), Map.of("dineIn", Map.of("guests", 3), "version", merged.get("version").asInt()))
                .andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        action(cashier, merged, "hold").andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        move(cashier, merged, table("J12")).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
    }

    @Test
    void Q48_inactiveOrUnknownTable_is422_notOccupied409_andNotA404() throws Exception {
        String t = table("J13");
        JsonNode row = body(doGet(owner, "/tables/" + t));
        doPut(owner, "/tables/" + t, Map.of("number", "J13", "section", "Main", "seats", 4, "active", false, "version", row.get("version").asInt()))
                .andExpect(status().isOk());
        create(cashier, Map.of("orderType", "DINE_IN", "dineIn", Map.of("tableId", t, "guests", 2))).andExpect(fieldError("dineIn.tableId"));
        create(cashier, Map.of("orderType", "DINE_IN", "dineIn", Map.of("tableId", UUID.randomUUID().toString(), "guests", 2)))
                .andExpect(fieldError("dineIn.tableId"));
    }

    @Test
    void Q49_merge_creditOrdersOfDifferentCustomers_409_sameCustomer_ok() throws Exception {
        String nimali = customer("Nimali", "ACTIVE");
        String kasun = customer("Kasun", "ACTIVE");
        JsonNode a = creditDineIn(nimali, table("J6"));
        JsonNode b = creditDineIn(kasun, table("J7"));
        JsonNode c = creditDineIn(nimali, table("J8"));
        merge(cashier, a, b).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        merge(cashier, a, dineIn(cashier, table("J9"))).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));   // credit into plain dine-in
        merge(cashier, a, c).andExpect(status().isOk());
    }

    private JsonNode creditDineIn(String customerId, String tableId) throws Exception {
        return body(create(cashier, Map.of("orderType", "CREDIT", "serviceMode", "DINE_IN", "customerId", customerId,
                "dineIn", Map.of("tableId", tableId, "guests", 2))).andExpect(status().isCreated()));
    }

    // ------------------------------------------------------------------ split

    @Test
    void P1_DIN_05_split_onTheSameTable_totalsAddUp_kotHistoryStays_audited_idempotent() throws Exception {
        jdbc.update("UPDATE service_charge_rule SET rate = 10.00 WHERE order_type = 'DINE_IN'");
        String t1 = table("K1");
        JsonNode order = add(cashier, dineIn(cashier, t1), rice, 2);
        order = add(cashier, order, burger, 1, hot);
        order = sent(cashier, order);
        order = add(cashier, order, juice, 3);   // one pending line after the send
        BigDecimal before = money(order, "total");
        assertThat(order.get("kots")).hasSize(2);
        String riceLine = lineId(order, 0);
        String juiceLine = lineId(order, 2);

        UUID key = UUID.randomUUID();
        JsonNode result = body(split(cashier, order, List.of(riceLine, juiceLine), t1, key).andExpect(status().isCreated()));
        JsonNode source = result.get("source");
        JsonNode created = result.get("created");
        assertThat(source.get("id").asText()).isEqualTo(id(order));
        assertThat(created.get("orderNo").asInt()).isGreaterThan(source.get("orderNo").asInt());
        assertThat(created.at("/dineIn/tableId").asText()).isEqualTo(t1);
        assertThat(created.at("/dineIn/guests").asInt()).isEqualTo(2);
        assertThat(created.get("lines")).hasSize(2);
        assertThat(source.get("lines")).hasSize(1);
        assertThat(source.at("/lines/0/name").asText()).isEqualTo("Burger");
        assertThat(money(source, "total").add(money(created, "total"))).isEqualByComparingTo(before);
        assertThat(money(created, "subtotal")).isEqualByComparingTo("1800.00");   // rice 900 + juice 900
        assertThat(source.get("kots")).hasSize(2);                                // KOT history stays with the source
        assertThat(created.get("kots")).isEmpty();
        assertThat(created.get("status").asText()).isEqualTo("SENT_TO_KITCHEN");   // it holds a sent line
        assertThat(created.get("lines").findValuesAsText("status")).containsExactlyInAnyOrder("SENT", "PENDING");

        // two open orders share the table; it is OCCUPIED; creating another order there is still refused
        JsonNode status = body(doGet(cashier, "/tables/status").andExpect(status().isOk()));
        JsonNode entry = null;
        for (JsonNode e : status) {
            if (e.get("tableId").asText().equals(t1)) {
                entry = e;
            }
        }
        assertThat(entry).isNotNull();
        assertThat(entry.get("status").asText()).isEqualTo("OCCUPIED");
        assertThat(entry.get("orders")).hasSize(2);
        create(cashier, Map.of("orderType", "DINE_IN", "dineIn", Map.of("tableId", t1, "guests", 1))).andExpect(problem(409, "TABLE_OCCUPIED"));

        doGet(owner, "/audit-log?entityType=ORDER&entityId=" + id(order) + "&action=UPDATE")
                .andExpect(jsonPath("$.items[0].reason").value("Split into order " + created.get("orderNo").asInt()));
        doGet(owner, "/audit-log?entityType=ORDER&entityId=" + id(created) + "&action=CREATE")
                .andExpect(jsonPath("$.items[0].reason").value("Split from order " + source.get("orderNo").asInt()));

        // same key + same body: the same response, no third order
        JsonNode again = body(split(cashier, order, List.of(riceLine, juiceLine), t1, key).andExpect(status().isCreated()));
        assertThat(again).isEqualTo(result);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class)).isEqualTo(2);
    }

    @Test
    void P1_DIN_05_split_toAnotherFreeTable_orAnOccupiedOne_andRules() throws Exception {
        String t1 = table("K2");
        String t2 = table("K3");
        String t3 = table("K4");
        JsonNode order = add(cashier, add(cashier, dineIn(cashier, t1), rice, 1), juice, 1);
        dineIn(cashier, t2);
        String l1 = lineId(order, 0);

        split(cashier, order, List.of(l1), t2, UUID.randomUUID()).andExpect(problem(409, "TABLE_OCCUPIED"));
        split(cashier, order, List.of(lineId(order, 0), lineId(order, 1)), t3, UUID.randomUUID()).andExpect(fieldError("lineIds"));   // one must stay
        split(cashier, order, List.of(UUID.randomUUID().toString()), t3, UUID.randomUUID()).andExpect(fieldError("lineIds"));
        split(cashier, order, List.of(l1), UUID.randomUUID().toString(), UUID.randomUUID()).andExpect(fieldError("tableId"));

        JsonNode result = body(split(cashier, order, List.of(l1), t3, UUID.randomUUID()).andExpect(status().isCreated()));
        assertThat(result.at("/created/dineIn/tableNumber").asText()).isEqualTo("K4");
        assertThat(result.at("/source/lines")).hasSize(1);

        // an order with a single line cannot be split at all
        JsonNode single = add(cashier, dineIn(cashier, table("K5")), rice, 1);
        assertThat(actions(single)).doesNotContain("SPLIT");
        split(cashier, single, List.of(lineId(single, 0)), table("K6"), UUID.randomUUID()).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
    }

    @Test
    void P1_DIN_05_split_cancelledLinesStayAndAreNotMoved() throws Exception {
        JsonNode order = add(cashier, add(cashier, add(cashier, dineIn(cashier, table("K7")), rice, 1), juice, 1), kottu, 1);
        order = body(removeLine(cashier, order, lineId(order, 1)).andExpect(status().isOk()));
        String cancelled = lineId(order, 1);
        split(cashier, order, List.of(cancelled), table("K8"), UUID.randomUUID()).andExpect(fieldError("lineIds"));
        JsonNode result = body(split(cashier, order, List.of(lineId(order, 0)), table("K9"), UUID.randomUUID()).andExpect(status().isCreated()));
        assertThat(result.at("/source/lines")).hasSize(2);   // the cancelled juice and the kottu
        assertThat(result.at("/source/lines").findValuesAsText("status")).containsExactlyInAnyOrder("CANCELLED", "PENDING");
    }

    // ------------------------------------------------------------------ concurrency, table status

    @Test
    void P1_DIN_04_tableStatus_listsEveryActiveTable_withItsOpenOrders() throws Exception {
        String t1 = table("L1");
        String t2 = table("L2");
        JsonNode order = add(cashier, dineIn(cashier, t1), rice, 2);
        JsonNode all = body(doGet(cashier, "/tables/status").andExpect(status().isOk()));
        assertThat(all).hasSize(2);
        JsonNode first = all.get(0);
        assertThat(first.get("tableNumber").asText()).isEqualTo("L1");
        assertThat(first.get("status").asText()).isEqualTo("OCCUPIED");
        assertThat(first.at("/orders/0/orderId").asText()).isEqualTo(id(order));
        assertThat(first.at("/orders/0/guests").asInt()).isEqualTo(2);
        assertThat(first.at("/orders/0/total").asText()).isEqualTo("900.00");
        assertThat(all.get(1).get("status").asText()).isEqualTo("FREE");
        assertThat(all.get(1).get("orders")).isEmpty();
        assertThat(all.get(1).get("tableId").asText()).isEqualTo(t2);

        // a deactivated table is not listed
        JsonNode tableRow = body(doGet(owner, "/tables/" + t2));
        doPut(owner, "/tables/" + t2, Map.of("number", "L2", "section", "Main", "seats", 4, "active", false, "version", tableRow.get("version").asInt()))
                .andExpect(status().isOk());
        assertThat(body(doGet(cashier, "/tables/status"))).hasSize(1);
        doGet(asRole(SystemRole.INVENTORY), "/tables/status").andExpect(forbidden());
    }
}
