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
import com.santhula.rms.support.IntegrationTestBase;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

/** POST /orders (m1.2-scope.md §3, §6): every order type, the rules at create, numbering and idempotency. */
class CreateOrderIT extends IntegrationTestBase {

    @Autowired
    JdbcTemplate jdbc;

    private Session owner;
    private Session cashier;
    private String tableId;
    private String tableNumber;

    @BeforeEach
    void start() throws Exception {
        resetDatabase();
        owner = asOwner();
        cashier = asRole(SystemRole.CASHIER);
        tableNumber = unique("T").substring(0, 8);
        tableId = createTable(tableNumber);
    }

    // ------------------------------------------------------------------ helpers

    private String createTable(String number) throws Exception {
        return body(doPost(owner, "/tables", Map.of("number", number, "section", "Main", "seats", 4))
                .andExpect(status().isCreated())).get("id").asText();
    }

    private ResultActions create(Session s, Object body) throws Exception {
        return create(s, body, UUID.randomUUID());
    }

    private ResultActions create(Session s, Object body, UUID key) throws Exception {
        return perform(s, post(API + "/orders").header("Idempotency-Key", key.toString()), body);
    }

    private Map<String, Object> dineIn(String table, int guests) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("orderType", "DINE_IN");
        body.put("dineIn", Map.of("tableId", table, "guests", guests, "waiterName", "Kamal"));
        return body;
    }

    private UUID customer(String name, String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO customer (id, branch_id, name, phone, address, credit_status) "
                        + "VALUES (?, '00000000-0000-0000-0000-000000000001', ?, ?, '12 Temple Road', ?)",
                id, name, "07" + (System.nanoTime() % 100_000_000), status);
        return id;
    }

    private String deliveryArea(String fee) throws Exception {
        return body(doPost(owner, "/delivery-areas", Map.of("name", unique("Area "), "fee", fee))
                .andExpect(status().isCreated())).get("id").asText();
    }

    private <T> List<T> inParallel(List<Callable<T>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        try {
            CountDownLatch ready = new CountDownLatch(calls.size());
            CountDownLatch go = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> call : calls) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return call.call();
                }));
            }
            ready.await();
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) {
                results.add(f.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ dine-in

    @Test
    void P1_ORD_01_P1_DIN_01_dineInOrder_opensEmpty_atTheCallersTerminal_withTheServiceChargeRate() throws Exception {
        jdbc.update("UPDATE service_charge_rule SET rate = 10.00 WHERE order_type = 'DINE_IN'");

        JsonNode order = body(create(cashier, dineIn(tableId, 4)).andExpect(status().isCreated()));

        assertThat(order.get("orderNo").asInt()).isEqualTo(1);
        assertThat(order.get("orderType").asText()).isEqualTo("DINE_IN");
        assertThat(order.get("status").asText()).isEqualTo("OPEN");
        assertThat(order.get("priceList").asText()).isEqualTo("LOCAL");
        assertThat(order.get("held").asBoolean()).isFalse();
        assertThat(order.at("/terminal/id").asText()).isEqualTo(cashier.terminalId().toString());
        assertThat(order.at("/createdBy/username").asText()).isEqualTo(cashier.username());
        assertThat(order.at("/dineIn/tableId").asText()).isEqualTo(tableId);
        assertThat(order.at("/dineIn/tableNumber").asText()).isEqualTo(tableNumber);
        assertThat(order.at("/dineIn/guests").asInt()).isEqualTo(4);
        assertThat(order.at("/dineIn/waiterName").asText()).isEqualTo("Kamal");
        assertThat(order.has("takeaway")).isFalse();
        assertThat(order.has("delivery")).isFalse();
        assertThat(order.has("serviceMode")).isFalse();
        assertThat(order.get("lines")).isEmpty();
        assertThat(order.get("kots")).isEmpty();
        assertThat(order.get("serviceChargeRate").asText()).isEqualTo("10.00");
        assertThat(order.get("taxRate").asText()).isEqualTo("0.00");
        for (String money : List.of("subtotal", "serviceCharge", "discountTotal", "taxTotal", "total")) {
            assertThat(order.get(money).asText()).as(money).isEqualTo("0.00");
        }
        assertThat(order.get("version").asInt()).isZero();
        assertThat(order.get("businessDate").asText()).isNotEmpty();
        // An empty OPEN dine-in order: edit, add, hold and table ops; nothing to send or split yet.
        List<String> actions = new ArrayList<>();
        order.get("allowedActions").forEach(a -> actions.add(a.asText()));
        assertThat(actions).containsExactlyInAnyOrder("UPDATE_ORDER", "ADD_LINE", "CHANGE_PRICE_LIST", "HOLD",
                "MOVE_TABLE", "MERGE");

        // Status history starts with the create (no from-status).
        Map<String, Object> history = jdbc.queryForMap(
                "SELECT from_status, to_status, by_user, terminal_id FROM order_status_history WHERE order_id = ?::uuid",
                order.get("id").asText());
        assertThat(history.get("from_status")).isNull();
        assertThat(history.get("to_status")).isEqualTo("OPEN");
        assertThat(history.get("by_user")).isEqualTo(cashier.userId());
        assertThat(history.get("terminal_id")).isEqualTo(cashier.terminalId());
    }

    @Test
    void P1_DIN_01_tableAndGuestsRequired_unknownTable_422_occupiedTable_409() throws Exception {
        create(cashier, Map.of("orderType", "DINE_IN")).andExpect(fieldError("dineIn"));
        create(cashier, Map.of("orderType", "DINE_IN", "dineIn", Map.of("tableId", tableId))).andExpect(fieldError("dineIn.guests"));
        create(cashier, Map.of("orderType", "DINE_IN", "dineIn", Map.of("tableId", tableId, "guests", 0)))
                .andExpect(fieldError("dineIn.guests"));
        create(cashier, dineIn(UUID.randomUUID().toString(), 2)).andExpect(fieldError("dineIn.tableId"));
        Map<String, Object> withTakeaway = dineIn(tableId, 2);
        withTakeaway.put("takeaway", Map.of("tokenNo", "5"));
        create(cashier, withTakeaway).andExpect(fieldError("takeaway"));

        create(cashier, dineIn(tableId, 2)).andExpect(status().isCreated());
        create(cashier, dineIn(tableId, 3)).andExpect(problem(409, "TABLE_OCCUPIED"))
                .andExpect(jsonPath("$.detail").value(Matchers.containsString(tableNumber)));
    }

    @Test
    void P1_DIN_01_twoTerminalsOpeningTheSameTableAtOnce_onlyOneGetsIt() throws Exception {
        Session second = asRole(SystemRole.CASHIER);
        List<Integer> statuses = inParallel(List.of(
                () -> create(cashier, dineIn(tableId, 2)).andReturn().getResponse().getStatus(),
                () -> create(second, dineIn(tableId, 2)).andReturn().getResponse().getStatus()));
        assertThat(statuses).containsExactlyInAnyOrder(201, 409);
    }

    // ------------------------------------------------------------------ takeaway

    @Test
    void P1_TKW_01_CR1_takeaway_getsTheNextTokenOfTheDay_nameOptional_typedTokenIgnored() throws Exception {
        JsonNode bare = body(create(cashier, Map.of("orderType", "TAKEAWAY")).andExpect(status().isCreated()));   // no name: fine
        assertThat(bare.at("/takeaway/tokenNo").asText()).isEqualTo("1");
        assertThat(bare.at("/takeaway/takeawayName").isMissingNode()).isTrue();
        JsonNode blank = body(create(cashier, Map.of("orderType", "TAKEAWAY", "takeaway", Map.of("takeawayName", "  ")))
                .andExpect(status().isCreated()));
        assertThat(blank.at("/takeaway/tokenNo").asText()).isEqualTo("2");
        assertThat(blank.at("/takeaway/takeawayName").isMissingNode()).isTrue();

        JsonNode byName = body(create(cashier, Map.of("orderType", "TAKEAWAY", "takeaway", Map.of("takeawayName", " Sunil ")))
                .andExpect(status().isCreated()));
        assertThat(byName.at("/takeaway/takeawayName").asText()).isEqualTo("Sunil");
        assertThat(byName.at("/takeaway/tokenNo").asText()).isEqualTo("3");

        // a typed token is not accepted any more (one source of truth): the unknown property is ignored
        JsonNode byToken = body(create(cashier, Map.of("orderType", "TAKEAWAY", "takeaway", Map.of("tokenNo", "17")))
                .andExpect(status().isCreated()));
        assertThat(byToken.at("/takeaway/tokenNo").asText()).isEqualTo("4");
        assertThat(byToken.get("orderNo").asInt()).isEqualTo(byName.get("orderNo").asInt() + 1);
        // dine-in orders get no token and still refuse a takeaway part
        JsonNode dine = body(create(cashier, dineIn(tableId, 2)).andExpect(status().isCreated()));
        assertThat(dine.has("takeaway")).isFalse();
        doGet(cashier, "/orders?orderType=TAKEAWAY").andExpect(jsonPath("$.items[0].tokenNo").value("4"));
        // Takeaway goes to the kitchen only after payment (M1.4), so no send; nothing to send yet anyway.
        List<String> actions = new ArrayList<>();
        byToken.get("allowedActions").forEach(a -> actions.add(a.asText()));
        assertThat(actions).containsExactlyInAnyOrder("UPDATE_ORDER", "ADD_LINE", "CHANGE_PRICE_LIST", "HOLD");
    }

    // ------------------------------------------------------------------ delivery

    @Test
    void P1_DEL_01_delivery_needsCustomerAddressAndArea_feeComesFromTheArea() throws Exception {
        UUID nimali = customer("Nimali Silva", "ACTIVE");
        String area = deliveryArea("250.00");

        create(cashier, Map.of("orderType", "DELIVERY")).andExpect(fieldError("delivery")).andExpect(fieldError("customerId"));
        create(cashier, Map.of("orderType", "DELIVERY", "customerId", nimali,
                "delivery", Map.of("address", "1 Lake Rd", "deliveryAreaId", UUID.randomUUID())))
                .andExpect(fieldError("delivery.deliveryAreaId"));
        create(cashier, Map.of("orderType", "DELIVERY", "customerId", UUID.randomUUID(),
                "delivery", Map.of("address", "1 Lake Rd", "deliveryAreaId", area)))
                .andExpect(fieldError("customerId"));

        JsonNode order = body(create(cashier, Map.of("orderType", "DELIVERY", "customerId", nimali,
                "delivery", Map.of("address", "Office, 5 Main St", "deliveryAreaId", area))).andExpect(status().isCreated()));
        assertThat(order.at("/customer/name").asText()).isEqualTo("Nimali Silva");
        assertThat(order.at("/customer/address").asText()).isEqualTo("12 Temple Road");
        assertThat(order.at("/delivery/address").asText()).isEqualTo("Office, 5 Main St");   // this order's address
        assertThat(order.at("/delivery/deliveryFee").asText()).isEqualTo("250.00");
        assertThat(order.at("/delivery/deliveryAreaName").asText()).startsWith("Area ");
        assertThat(order.get("total").asText()).isEqualTo("250.00");

        // A later fee change does not alter the order (the fee was copied).
        jdbc.update("UPDATE delivery_area SET fee = 400.00 WHERE id = ?::uuid", area);
        assertThat(jdbc.queryForObject("SELECT delivery_fee::text FROM order_delivery WHERE order_id = ?::uuid", String.class,
                order.get("id").asText())).isEqualTo("250.00");
    }

    @Test
    void deliveryArea_inactive_isRefused() throws Exception {
        String area = deliveryArea("100.00");
        jdbc.update("UPDATE delivery_area SET active = false WHERE id = ?::uuid", area);
        create(cashier, Map.of("orderType", "DELIVERY", "customerId", customer("Ravi", "ACTIVE"),
                "delivery", Map.of("address", "1 Lake Rd", "deliveryAreaId", area)))
                .andExpect(fieldError("delivery.deliveryAreaId"));
    }

    // ------------------------------------------------------------------ credit

    @Test
    void P1_CRD_01_credit_needsServiceModeAndAnActiveCustomer_andFollowsTheModesRules() throws Exception {
        UUID active = customer("Hotel Guest Co", "ACTIVE");
        UUID blocked = customer("Late Payer", "BLOCKED");

        create(cashier, Map.of("orderType", "CREDIT", "customerId", active)).andExpect(fieldError("serviceMode"));
        create(cashier, Map.of("orderType", "DINE_IN", "serviceMode", "DINE_IN", "dineIn", Map.of("tableId", tableId, "guests", 2)))
                .andExpect(fieldError("serviceMode"));
        create(cashier, Map.of("orderType", "CREDIT", "serviceMode", "TAKEAWAY")).andExpect(fieldError("customerId"));
        create(cashier, Map.of("orderType", "CREDIT", "serviceMode", "TAKEAWAY", "customerId", blocked))
                .andExpect(problem(409, "CUSTOMER_BLOCKED"));
        // Credit dine-in follows the dine-in rules: a table is required.
        create(cashier, Map.of("orderType", "CREDIT", "serviceMode", "DINE_IN", "customerId", active)).andExpect(fieldError("dineIn"));

        JsonNode takeaway = body(create(cashier, Map.of("orderType", "CREDIT", "serviceMode", "TAKEAWAY", "customerId", active))
                .andExpect(status().isCreated()));
        assertThat(takeaway.get("serviceMode").asText()).isEqualTo("TAKEAWAY");
        assertThat(takeaway.at("/customer/id").asText()).isEqualTo(active.toString());

        JsonNode dineIn = body(create(cashier, Map.of("orderType", "CREDIT", "serviceMode", "DINE_IN", "customerId", active,
                "dineIn", Map.of("tableId", tableId, "guests", 2))).andExpect(status().isCreated()));
        assertThat(dineIn.at("/dineIn/tableNumber").asText()).isEqualTo(tableNumber);
        // A blocked customer is still a customer for non-credit orders (blocked = no credit).
        create(cashier, Map.of("orderType", "DELIVERY", "customerId", blocked,
                "delivery", Map.of("address", "1 Lake Rd", "deliveryAreaId", deliveryArea("0.00")))).andExpect(status().isCreated());
    }

    @Test
    void P1_MENU_04_priceList_isLocalByDefault_andForeignWhenChosen() throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("orderType", "TAKEAWAY", "takeaway", Map.of("tokenNo", "1"),
                "priceList", "FOREIGN"));
        create(cashier, body).andExpect(status().isCreated()).andExpect(jsonPath("$.priceList").value("FOREIGN"));
    }

    // ------------------------------------------------------------------ who may create

    @Test
    void Q_M12_1_reception_createsDineInOrdersOnly() throws Exception {
        Session reception = asRole(SystemRole.RECEPTIONIST);
        create(reception, Map.of("orderType", "TAKEAWAY", "takeaway", Map.of("tokenNo", "3"))).andExpect(forbidden());
        create(reception, Map.of("orderType", "CREDIT", "serviceMode", "DINE_IN", "customerId", customer("X", "ACTIVE"),
                "dineIn", Map.of("tableId", tableId, "guests", 2))).andExpect(forbidden());
        create(reception, dineIn(tableId, 2)).andExpect(status().isCreated());
    }

    @Test
    void ADR008_personalSession_isRefused_TERMINAL_REQUIRED() throws Exception {
        Session personal = loginPersonal(OWNER, OWNER_PASSWORD);
        create(personal, dineIn(tableId, 2)).andExpect(problem(403, "TERMINAL_REQUIRED"));
    }

    @Test
    void noToken_401_andNoPermission_403() throws Exception {
        create(null, dineIn(tableId, 2)).andExpect(problem(401, "UNAUTHENTICATED"));
        Session inventory = asRole(SystemRole.INVENTORY);
        create(inventory, dineIn(tableId, 2)).andExpect(forbidden());
    }

    // ------------------------------------------------------------------ idempotency (P1-ORD-10)

    @Test
    void P1_ORD_10_sameKeyAndBody_returnsTheSameOrder_differentBody_422_noKey_400() throws Exception {
        UUID key = UUID.randomUUID();
        Map<String, Object> body = Map.of("orderType", "TAKEAWAY", "takeaway", Map.of("takeawayName", "Sunil"));

        JsonNode first = body(create(cashier, body, key).andExpect(status().isCreated()));
        JsonNode again = body(create(cashier, body, key).andExpect(status().isCreated()));
        assertThat(again).isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class)).isEqualTo(1);

        create(cashier, Map.of("orderType", "TAKEAWAY", "takeaway", Map.of("takeawayName", "Kamal")), key)
                .andExpect(problem(422, "IDEMPOTENCY_MISMATCH"));
        perform(cashier, post(API + "/orders"), body).andExpect(status().isBadRequest());

        // The key is per user: another cashier with the same key gets their own order.
        Session other = asRole(SystemRole.CASHIER);
        JsonNode theirs = body(create(other, body, key).andExpect(status().isCreated()));
        assertThat(theirs.get("id").asText()).isNotEqualTo(first.get("id").asText());
    }

    @Test
    void P1_ORD_10_failedRequest_storesNothing_soTheRetryWorks() throws Exception {
        UUID key = UUID.randomUUID();
        create(cashier, dineIn(tableId, 2)).andExpect(status().isCreated());
        Map<String, Object> second = Map.of("orderType", "DINE_IN", "dineIn", Map.of("tableId", tableId, "guests", 2));
        create(cashier, second, key).andExpect(problem(409, "TABLE_OCCUPIED"));
        jdbc.update("UPDATE order_dine_in SET released_at = now() WHERE table_id = ?::uuid", tableId);
        create(cashier, second, key).andExpect(status().isCreated());
    }

    @Test
    void P1_ORD_10_parallelRetriesWithTheSameKey_createOneOrder() throws Exception {
        UUID key = UUID.randomUUID();
        Map<String, Object> body = Map.of("orderType", "TAKEAWAY", "takeaway", Map.of("tokenNo", "9"));
        List<Callable<String>> calls = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            calls.add(() -> body(create(cashier, body, key).andExpect(status().isCreated())).get("id").asText());
        }
        List<String> ids = inParallel(calls);
        assertThat(ids).containsOnly(ids.get(0));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ numbers (P1-ORD-02, §3.2, §3.3)

    @Test
    void P1_ORD_02_P1_TKW_01_fiftyParallelCreates_getFiftyConsecutiveOrderNumbersAndTokens() throws Exception {
        List<Callable<JsonNode>> calls = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            calls.add(() -> body(create(cashier, Map.of("orderType", "TAKEAWAY")).andExpect(status().isCreated())));
        }
        List<JsonNode> orders = inParallel(calls);
        List<Integer> expected = java.util.stream.IntStream.rangeClosed(1, 50).boxed().toList();
        assertThat(orders.stream().map(o -> o.get("orderNo").asInt()).toList()).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(orders.stream().map(o -> Integer.parseInt(o.at("/takeaway/tokenNo").asText())).toList())
                .containsExactlyInAnyOrderElementsOf(expected);   // gap-free like the order numbers (CR-1)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM business_day WHERE status = 'OPEN'", Integer.class)).isEqualTo(1);
    }

    @Test
    void P1_ORD_02_orderNumbersRestartOnTheNextBusinessDay_andTheOldDayIsClosed() throws Exception {
        Map<String, Object> body = Map.of("orderType", "TAKEAWAY", "takeaway", Map.of("tokenNo", "1"));
        create(cashier, body).andExpect(status().isCreated());
        JsonNode second = body(create(cashier, body).andExpect(status().isCreated()));
        assertThat(second.get("orderNo").asInt()).isEqualTo(2);
        LocalDate today = LocalDate.parse(second.get("businessDate").asText());

        clock.advance(Duration.ofDays(1));
        Session nextShift = asRole(SystemRole.CASHIER);   // yesterday's access token has expired
        JsonNode tomorrow = body(create(nextShift, body).andExpect(status().isCreated()));
        assertThat(tomorrow.get("orderNo").asInt()).isEqualTo(1);
        assertThat(LocalDate.parse(tomorrow.get("businessDate").asText())).isEqualTo(today.plusDays(1));
        assertThat(jdbc.queryForList("SELECT status FROM business_day ORDER BY business_date", String.class))
                .containsExactly("CLOSED", "OPEN");
    }

    @Test
    void closedBusinessDay_refusesNewOrders() throws Exception {
        Map<String, Object> body = Map.of("orderType", "TAKEAWAY", "takeaway", Map.of("tokenNo", "1"));
        create(cashier, body).andExpect(status().isCreated());
        jdbc.update("UPDATE business_day SET status = 'CLOSED', closed_at = now()");
        create(cashier, body).andExpect(problem(409, "BUSINESS_DAY_CLOSED"));
    }

    @Test
    void orderOperations_onAnUnknownOrder_404() throws Exception {
        doPost(cashier, "/orders/" + UUID.randomUUID() + "/hold", Map.of("version", 0)).andExpect(problem(404, "NOT_FOUND"));
    }

    // ------------------------------------------------------------------ GET /orders/{orderId}

    @Test
    void P1_ORD_09_getOrder_returnsTheOrderAsCreated_toAnyPosTerminal() throws Exception {
        UUID nimali = customer("Nimali Silva", "ACTIVE");
        JsonNode created = body(create(cashier, Map.of("orderType", "DELIVERY", "customerId", nimali,
                "delivery", Map.of("address", "5 Main St", "deliveryAreaId", deliveryArea("150.00")))).andExpect(status().isCreated()));

        Session otherTerminal = asRole(SystemRole.CASHIER);
        JsonNode read = body(doGet(otherTerminal, "/orders/" + created.get("id").asText()).andExpect(status().isOk()));
        assertThat(read).isEqualTo(created);   // same order, same terminal (where it was taken), same actions
        assertThat(read.at("/terminal/id").asText()).isEqualTo(cashier.terminalId().toString());

        JsonNode dineIn = body(create(cashier, dineIn(tableId, 2)).andExpect(status().isCreated()));
        assertThat(body(doGet(otherTerminal, "/orders/" + dineIn.get("id").asText()))).isEqualTo(dineIn);
    }

    @Test
    void getOrder_yesterdaysOrder_keepsItsOwnBusinessDate() throws Exception {
        JsonNode yesterday = body(create(cashier, Map.of("orderType", "TAKEAWAY")).andExpect(status().isCreated()));
        create(cashier, Map.of("orderType", "TAKEAWAY")).andExpect(jsonPath("$.takeaway.tokenNo").value("2"));

        clock.advance(Duration.ofDays(1));
        Session today = asRole(SystemRole.CASHIER);
        create(today, Map.of("orderType", "TAKEAWAY")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.takeaway.tokenNo").value("1"));   // tokens restart each business day (CR-1)

        JsonNode read = body(doGet(today, "/orders/" + yesterday.get("id").asText()).andExpect(status().isOk()));
        assertThat(read.get("businessDate").asText()).isEqualTo(yesterday.get("businessDate").asText());
        assertThat(read.get("orderNo").asInt()).isEqualTo(1);
    }

    @Test
    void getOrder_unknown_404_personalSession_403_noPermission_403() throws Exception {
        doGet(cashier, "/orders/" + UUID.randomUUID()).andExpect(problem(404, "NOT_FOUND"));
        String id = body(create(cashier, dineIn(tableId, 2))).get("id").asText();
        doGet(loginPersonal(OWNER, OWNER_PASSWORD), "/orders/" + id).andExpect(problem(403, "TERMINAL_REQUIRED"));
        doGet(asRole(SystemRole.INVENTORY), "/orders/" + id).andExpect(forbidden());
    }
}
