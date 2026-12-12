package com.santhula.rms.printing;

import static com.santhula.rms.support.ProblemMatchers.fieldError;
import static com.santhula.rms.support.ProblemMatchers.forbidden;
import static com.santhula.rms.support.ProblemMatchers.problem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhula.rms.auth.domain.SystemRole;
import com.santhula.rms.printing.service.PrintAgentPresence;
import com.santhula.rms.printing.service.PrintQueueService;
import com.santhula.rms.support.BrokerMessages;
import com.santhula.rms.support.IntegrationTestBase;
import java.time.Duration;
import java.util.ArrayList;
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
 * The print queue and the print agent's side of it (P1-BILL-05, P1-BILL-07, ADR-009, m1.3-scope.md 3.7-3.10, 3.14).
 */
class PrintingIT extends IntegrationTestBase {

    @Autowired
    @Qualifier("brokerChannel")
    ExecutorSubscribableChannel brokerChannel;
    @Autowired
    PrintAgentPresence presence;
    @Autowired
    PrintQueueService queue;

    private BrokerMessages broker;
    private Session owner;
    private TerminalKey pos;
    private Session cashier;
    private final List<String> sessions = new ArrayList<>();

    @BeforeEach
    void start() throws Exception {
        resetDatabase();
        broker = new BrokerMessages(brokerChannel);
        owner = asOwner();
        pos = registerTerminal("CASHIER_POS");
        cashier = login(createUser(owner, SystemRole.CASHIER, null), PASSWORD, pos);
    }

    @AfterEach
    void stop() {
        sessions.forEach(presence::disconnect);
        broker.close();
    }

    private void agentConnected(TerminalKey terminal) {
        String session = "test-" + UUID.randomUUID();
        sessions.add(session);
        presence.connect(session, terminal.id());
    }

    private ResultActions testPrint(Session s, UUID terminalId) throws Exception {
        return doPost(s, "/terminals/" + terminalId + "/test-print", null);
    }

    private ResultActions ack(TerminalKey agent, String jobId, Map<String, Object> body) throws Exception {
        return mvc.perform(post(API + "/print-jobs/" + jobId + "/ack").header("X-Terminal-Id", agent.id().toString())
                .header("X-Device-Token", agent.deviceToken()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private ResultActions agentQueue(TerminalKey agent) throws Exception {
        return mvc.perform(get(API + "/print-agent/jobs").header("X-Terminal-Id", agent.id().toString()).header("X-Device-Token", agent.deviceToken()));
    }

    // ------------------------------------------------------------------ test receipt, agent catch-up, ack

    @Test
    void P1_BILL_05_P1_BILL_07_testReceipt_waitsForTheAgent_isPrintedOnce_ackIsIdempotent() throws Exception {
        JsonNode job = body(testPrint(owner, pos.id()).andExpect(status().isCreated()));
        assertThat(job.get("type").asText()).isEqualTo("TEST");
        assertThat(job.get("status").asText()).isEqualTo("QUEUED");   // no agent connected
        assertThat(job.get("attempts").asInt()).isZero();
        JsonNode doc = job.get("document");
        assertThat(doc.get("width").asInt()).isEqualTo(48);
        List<String> texts = doc.get("elements").findValuesAsText("text");
        assertThat(texts.get(0)).isEqualTo("TEST RECEIPT");   // decision 14
        assertThat(texts).contains("Santhula Hotel");
        assertThat(String.join("\n", texts)).contains("Terminal: ").contains("(Asia/Colombo)");
        List<String> types = doc.get("elements").findValuesAsText("type");
        assertThat(types.get(types.size() - 2)).isEqualTo("CUT");
        assertThat(types.get(types.size() - 1)).isEqualTo("DRAWER_KICK");
        assertThat(doc.get("elements").findValuesAsText("left")).anyMatch(l -> l.startsWith("Bill No:"));   // the P1-BILL-07 layout
        assertThat(doc.get("elements").findValuesAsText("left")).contains("TOTAL", "Subtotal", "Service charge", "Change");

        // the agent catches up over REST after connecting
        JsonNode waiting = body(agentQueue(pos).andExpect(status().isOk()));
        assertThat(waiting).hasSize(1);
        assertThat(waiting.at("/0/document/elements").size()).isEqualTo(doc.get("elements").size());
        String id = job.get("id").asText();

        JsonNode printed = body(ack(pos, id, Map.of("status", "PRINTED")).andExpect(status().isOk()));
        assertThat(printed.get("status").asText()).isEqualTo("PRINTED");
        assertThat(printed.has("printedAt")).isTrue();
        JsonNode again = body(ack(pos, id, Map.of("status", "PRINTED")).andExpect(status().isOk()));
        assertThat(again.get("printedAt").asText()).isEqualTo(printed.get("printedAt").asText());   // nothing changed
        ack(pos, id, Map.of("status", "FAILED", "error", "paper out")).andExpect(jsonPath("$.status").value("PRINTED"));   // never back
        assertThat(body(agentQueue(pos))).isEmpty();
        doGet(owner, "/audit-log?entityType=PRINT_JOB&action=CREATE").andExpect(jsonPath("$.items[0].reason").value("Test receipt"));
    }

    @Test
    void ADR009_agentIdentity_wrongTokenOrDeactivatedTerminal_401_anotherTerminalsJob_403() throws Exception {
        String id = body(testPrint(owner, pos.id())).get("id").asText();
        TerminalKey other = registerTerminal("RECEPTION_POS");
        ack(other, id, Map.of("status", "PRINTED")).andExpect(forbidden());
        ack(new TerminalKey(pos.id(), "wrong-token"), id, Map.of("status", "PRINTED")).andExpect(problem(401, "AGENT_UNAUTHORIZED"));
        ack(new TerminalKey(UUID.randomUUID(), pos.deviceToken()), id, Map.of("status", "PRINTED")).andExpect(problem(401, "AGENT_UNAUTHORIZED"));
        agentQueue(new TerminalKey(pos.id(), "wrong-token")).andExpect(problem(401, "AGENT_UNAUTHORIZED"));
        assertThat(body(agentQueue(other))).isEmpty();   // only its own queue
        ack(pos, id, Map.of("status", "FAILED")).andExpect(fieldError("error"));
        ack(pos, UUID.randomUUID().toString(), Map.of("status", "PRINTED")).andExpect(problem(404, "NOT_FOUND"));

        doPost(owner, "/terminals/" + pos.id() + "/deactivate", null).andExpect(status().is2xxSuccessful());
        ack(pos, id, Map.of("status", "PRINTED")).andExpect(problem(401, "AGENT_UNAUTHORIZED"));
        testPrint(owner, pos.id()).andExpect(problem(409, "TERMINAL_INACTIVE"));
        // a bearer token is not an agent identity
        mvc.perform(get(API + "/print-agent/jobs").header("Authorization", "Bearer " + owner.accessToken())).andExpect(status().is4xxClientError());
    }

    // ------------------------------------------------------------------ push, timeout, retry

    @Test
    void P1_BILL_05_connectedAgent_getsThePush_unansweredFor60s_failsWithAnAlert_retryRequeues() throws Exception {
        agentConnected(pos);
        JsonNode job = body(testPrint(owner, pos.id()).andExpect(status().isCreated()));
        assertThat(job.get("status").asText()).isEqualTo("SENT");
        assertThat(job.get("attempts").asInt()).isEqualTo(1);
        String id = job.get("id").asText();
        BrokerMessages.Sent push = broker.await("/topic/print." + pos.id(), "PRINT_JOB", 1).get(0);
        assertThat(push.data().get("id").asText()).isEqualTo(id);
        assertThat(push.data().at("/document/width").asInt()).isEqualTo(48);

        clock.advance(Duration.ofSeconds(59));
        assertThat(queue.failStuck()).isZero();
        clock.advance(Duration.ofSeconds(2));
        assertThat(queue.failStuck()).isEqualTo(1);
        BrokerMessages.Sent alert = broker.await("/topic/pos.alerts", "PRINT_FAILED", 1).get(0);
        assertThat(alert.data().get("jobId").asText()).isEqualTo(id);
        assertThat(alert.data().get("error").asText()).contains("60 seconds");

        Session cashierNow = login(cashier.username(), PASSWORD, pos);
        JsonNode failed = body(doGet(cashierNow, "/print-jobs?status=FAILED").andExpect(status().isOk()));
        assertThat(failed).hasSize(1);
        assertThat(failed.get(0).has("document")).isFalse();
        JsonNode retried = body(doPost(cashierNow, "/print-jobs/" + id + "/retry", null).andExpect(status().isOk()));
        assertThat(retried.get("status").asText()).isEqualTo("SENT");   // the agent is still connected: pushed again
        assertThat(retried.get("attempts").asInt()).isEqualTo(2);
        doPost(cashierNow, "/print-jobs/" + id + "/retry", null).andExpect(problem(409, "ILLEGAL_STATUS_TRANSITION"));
        assertThat(broker.await("/topic/print." + pos.id(), "PRINT_JOB", 2)).hasSize(2);
        doGet(owner, "/audit-log?entityType=PRINT_JOB&action=UPDATE").andExpect(jsonPath("$.items[0].reason").value("Print retried"));

        // the agent reports a printer failure: FAILED with its error text and an alert
        JsonNode reported = body(ack(pos, id, Map.of("status", "FAILED", "error", "Printer offline")).andExpect(status().isOk()));
        assertThat(reported.get("status").asText()).isEqualTo("FAILED");
        assertThat(reported.get("error").asText()).isEqualTo("Printer offline");
        assertThat(broker.await("/topic/pos.alerts", "PRINT_FAILED", 2)).hasSize(2);
    }

    @Test
    void P1_BILL_05_noAgentFor60s_failsAsNoAgentConnected_andReconnectDeliversTheWaitingJobs() throws Exception {
        String first = body(testPrint(owner, pos.id())).get("id").asText();
        clock.advance(Duration.ofSeconds(61));
        assertThat(queue.failStuck()).isEqualTo(1);
        assertThat(broker.await("/topic/pos.alerts", "PRINT_FAILED", 1).get(0).data().get("error").asText()).isEqualTo("No print agent connected");

        owner = asOwner();
        String second = body(testPrint(owner, pos.id())).get("id").asText();   // QUEUED, the agent is away
        agentConnected(pos);
        assertThat(queue.deliverPending(pos.id())).isEqualTo(1);   // what the subscribe of a reconnecting agent triggers
        assertThat(broker.await("/topic/print." + pos.id(), "PRINT_JOB", 1).get(0).data().get("id").asText()).isEqualTo(second);
        assertThat(first).isNotEqualTo(second);
    }

    // ------------------------------------------------------------------ rules and permissions

    @Test
    void P1_BILL_05_rules_testPrintOnlyForPosTerminals_listOwnTerminalOnly_permissions_personalSession() throws Exception {
        testPrint(owner, registerTerminal("KITCHEN").id()).andExpect(fieldError("terminalId"));
        testPrint(owner, UUID.randomUUID()).andExpect(problem(404, "NOT_FOUND"));
        testPrint(asRole(SystemRole.MANAGER), pos.id()).andExpect(forbidden());   // TERMINAL_MANAGE: owner only
        testPrint(loginPersonal(OWNER, OWNER_PASSWORD), pos.id()).andExpect(status().isCreated());   // admin screen, any session

        assertThat(body(doGet(cashier, "/print-jobs"))).hasSize(1);   // own terminal by default
        Session otherCashier = asRole(SystemRole.CASHIER);
        assertThat(body(doGet(otherCashier, "/print-jobs"))).isEmpty();
        doGet(otherCashier, "/print-jobs?terminalId=" + pos.id()).andExpect(forbidden());
        assertThat(body(doGet(owner, "/print-jobs?terminalId=" + pos.id()))).hasSize(1);   // TERMINAL_MANAGE sees any terminal
        String id = body(doGet(cashier, "/print-jobs")).get(0).get("id").asText();
        doPost(otherCashier, "/print-jobs/" + id + "/retry", null).andExpect(forbidden());

        Session personal = loginPersonal(OWNER, OWNER_PASSWORD);
        doGet(personal, "/print-jobs").andExpect(problem(403, "TERMINAL_REQUIRED"));
        doPost(personal, "/print-jobs/" + id + "/retry", null).andExpect(problem(403, "TERMINAL_REQUIRED"));
        for (SystemRole role : List.of(SystemRole.KITCHEN, SystemRole.RIDER, SystemRole.INVENTORY, SystemRole.HR)) {
            doGet(asRole(role), "/print-jobs").andExpect(forbidden());
        }
    }

    @Test
    void P1_BILL_05_getPrintJob_ownerFollowsATestPrintFromAPhone_posOnlyItsOwnTerminal() throws Exception {
        Session phone = loginPersonal(OWNER, OWNER_PASSWORD);   // no terminal session
        String id = body(testPrint(phone, pos.id()).andExpect(status().isCreated())).get("id").asText();
        JsonNode job = body(doGet(phone, "/print-jobs/" + id).andExpect(status().isOk()));
        assertThat(job.get("status").asText()).isEqualTo("QUEUED");
        assertThat(job.get("terminalId").asText()).isEqualTo(pos.id().toString());
        assertThat(job.at("/document/elements/0/text").asText()).isEqualTo("TEST RECEIPT");
        ack(pos, id, Map.of("status", "PRINTED")).andExpect(status().isOk());
        doGet(phone, "/print-jobs/" + id).andExpect(jsonPath("$.status").value("PRINTED"));

        doGet(cashier, "/print-jobs/" + id).andExpect(status().isOk());   // BILL_REPRINT on the job's own terminal
        doGet(asRole(SystemRole.CASHIER), "/print-jobs/" + id).andExpect(forbidden());   // another terminal
        doGet(loginPersonal(createUser(owner, SystemRole.MANAGER, null), PASSWORD), "/print-jobs/" + id).andExpect(forbidden());   // BILL_REPRINT, no terminal session
        doGet(asRole(SystemRole.KITCHEN), "/print-jobs/" + id).andExpect(forbidden());   // neither permission
        doGet(phone, "/print-jobs/" + UUID.randomUUID()).andExpect(problem(404, "NOT_FOUND"));
    }
}
