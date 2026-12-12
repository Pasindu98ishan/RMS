package com.santhula.rms.printing.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.santhula.rms.audit.service.AuditAction;
import com.santhula.rms.audit.service.AuditRecord;
import com.santhula.rms.audit.service.AuditService;
import com.santhula.rms.auth.service.TerminalService;
import com.santhula.rms.common.config.RmsProperties;
import com.santhula.rms.common.domain.TerminalType;
import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.common.messaging.StompPublisher;
import com.santhula.rms.common.security.CurrentActor;
import com.santhula.rms.printing.domain.PrintJob;
import com.santhula.rms.printing.domain.PrintJobStatus;
import com.santhula.rms.printing.domain.PrintJobType;
import com.santhula.rms.printing.repo.PrintJobRepository;
import com.santhula.rms.settings.service.SettingsService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The print queue of each POS terminal (P1-BILL-05, ADR-003, ADR-009, m1.3-scope.md section 3.8-3.10). A job is pushed
 * on {@code /topic/print.{terminalId}} as soon as the terminal's agent is connected (SENT), and again when the agent
 * reconnects; the agent prints a job id once and answers with an ack. A job the agent did not answer within 60 s, or
 * that waited 60 s with no agent connected, becomes FAILED and the POS gets PRINT_FAILED (retry offered). Every time
 * check reads the injectable clock.
 */
@Service
public class PrintQueueService {

    public static final Duration STUCK_AFTER = Duration.ofSeconds(60);
    public static final String PRINT_TOPIC = "/topic/print.";
    public static final String ALERTS_TOPIC = "/topic/pos.alerts";
    static final String TERMINAL_MANAGE = "TERMINAL_MANAGE";
    private static final Logger log = LoggerFactory.getLogger(PrintQueueService.class);

    /** A job as the API shows it (contract PrintJob). {@code document} is null in POS lists. */
    public record JobView(UUID id, UUID terminalId, String terminalName, String type, String status, int attempts, String error,
                          ReceiptDocument document, Instant createdAt, Instant sentAt, Instant printedAt) {
    }

    private final PrintJobRepository jobs;
    private final PrintAgentPresence presence;
    private final TerminalService terminals;
    private final SettingsService settings;
    private final AuditService audit;
    private final StompPublisher events;
    private final ObjectMapper json;
    private final RmsProperties properties;
    private final Clock clock;

    @SuppressWarnings("java:S107")
    public PrintQueueService(PrintJobRepository jobs, PrintAgentPresence presence, TerminalService terminals, SettingsService settings,
                             AuditService audit, StompPublisher events, ObjectMapper json, RmsProperties properties, Clock clock) {
        this.jobs = jobs;
        this.presence = presence;
        this.terminals = terminals;
        this.settings = settings;
        this.audit = audit;
        this.events = events;
        this.json = json;
        this.properties = properties;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ enqueue (also the API M1.4 bills use)

    /** Queues a document for a terminal and pushes it at once when its agent is connected. */
    @Transactional
    public JobView enqueue(UUID terminalId, PrintJobType type, ReceiptDocument document) {
        PrintJob job = jobs.saveAndFlush(new PrintJob(properties.branchId(), terminalId, type,
                json.convertValue(document, new TypeReference<Map<String, Object>>() { })));
        if (presence.connected(terminalId)) {
            push(job);
        }
        return view(job, true);
    }

    /** The test receipt (P1-BILL-05, decision 14): TEST RECEIPT, restaurant, terminal, date/time, a sample bill, cut, drawer kick. */
    @Transactional
    public JobView testPrint(UUID terminalId) {
        TerminalService.TerminalInfo terminal = terminals.info(terminalId).orElseThrow(() -> ApiException.notFound("This terminal"));
        if (terminal.type() != TerminalType.CASHIER_POS && terminal.type() != TerminalType.RECEPTION_POS) {
            throw ApiException.validation("terminalId", "Only a Cashier or Reception POS terminal has a receipt printer");
        }
        if (!terminal.active()) {
            throw ApiException.conflict("TERMINAL_INACTIVE", "Terminal switched off", "Terminal " + terminal.name() + " is deactivated.");
        }
        JobView job = enqueue(terminalId, PrintJobType.TEST, testReceipt(terminal.name()));
        audit.record(AuditRecord.of(AuditAction.CREATE, "PRINT_JOB", job.id())
                .after(Map.of("type", "TEST", "terminal", terminal.name())).reason("Test receipt").build());
        return job;
    }

    ReceiptDocument testReceipt(String terminalName) {
        var restaurant = settings.restaurant().value();
        var at = Instant.now(clock).atZone(properties.timeZone());
        ReceiptLayout.ReceiptData sample = new ReceiptLayout.ReceiptData(restaurant.name(), restaurant.address(), restaurant.phone(),
                restaurant.receiptFooter(), "TEST", 0, at, CurrentActor.current().map(CurrentActor::fullName).orElse("Test"), terminalName,
                "DINE-IN", "Table T1", "LOCAL",
                List.of(new ReceiptLayout.Line(2, "Chicken Fried Rice", new BigDecimal("1700.00"), List.of("Extra egg")),
                        new ReceiptLayout.Line(1, "Lime Juice", new BigDecimal("350.00"), List.of())),
                new BigDecimal("2050.00"), new BigDecimal("205.00"), "Staff 10%", new BigDecimal("225.50"), new BigDecimal("2029.50"),
                List.of(new ReceiptLayout.Tender("CASH", new BigDecimal("2500.00"))), new BigDecimal("470.50"), false, false,
                "*** TEST RECEIPT ***");
        ReceiptDocument body = ReceiptLayout.build(sample);
        ReceiptDocument.Builder b = ReceiptDocument.builder(body.width());
        b.text("TEST RECEIPT", "CENTER", true, true);
        b.center(restaurant.name());
        b.center("Terminal: " + terminalName);
        b.center(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").format(at) + " (Asia/Colombo)");
        b.rule("*");
        List<ReceiptDocument.Element> elements = new ArrayList<>(b.build().elements());
        elements.addAll(body.elements());   // the P1-BILL-07 layout with a sample bill, ending with the cut
        elements.add(new ReceiptDocument.Element("DRAWER_KICK", null, null, null, null, null, null, null, null));
        return new ReceiptDocument(body.version(), body.width(), List.copyOf(elements));
    }

    // ------------------------------------------------------------------ POS side

    /** Newest first; the caller's own terminal unless TERMINAL_MANAGE. */
    @Transactional(readOnly = true)
    public List<JobView> list(UUID terminalId, String status, int size) {
        UUID own = CurrentActor.require().terminalId();
        UUID target = terminalId == null ? own : terminalId;
        if (!target.equals(own) && !CurrentActor.hasPermission(TERMINAL_MANAGE)) {
            throw ApiException.forbidden("FORBIDDEN", "Not allowed", "You can only see the print jobs of this terminal.");
        }
        PageRequest page = PageRequest.of(0, size);
        List<PrintJob> list = status == null ? jobs.findByTerminalIdOrderByCreatedAtDesc(target, page)
                : jobs.findByTerminalIdAndStatusOrderByCreatedAtDesc(target, PrintJobStatus.valueOf(status), page);
        return list.stream().map(j -> view(j, false)).toList();
    }

    /**
     * One job with its document. TERMINAL_MANAGE reads any job from any session (Admin -> Terminals on a phone follows a
     * test print); anyone else only a job of the terminal they are logged in on (403 otherwise, also with no terminal).
     */
    @Transactional(readOnly = true)
    public JobView get(UUID jobId) {
        PrintJob job = jobs.findById(jobId).orElseThrow(() -> ApiException.notFound("This print job"));
        if (!CurrentActor.hasPermission(TERMINAL_MANAGE) && !job.getTerminalId().equals(CurrentActor.require().terminalId())) {
            throw ApiException.forbidden("FORBIDDEN", "Not allowed", "This print job belongs to another terminal.");
        }
        return view(job, true);
    }

    /** A FAILED job back in the queue (and pushed if the agent is there). Own terminal unless TERMINAL_MANAGE. */
    @Transactional
    public JobView retry(UUID jobId) {
        PrintJob job = jobs.findByIdForUpdate(jobId).orElseThrow(() -> ApiException.notFound("This print job"));
        if (!job.getTerminalId().equals(CurrentActor.require().terminalId()) && !CurrentActor.hasPermission(TERMINAL_MANAGE)) {
            throw ApiException.forbidden("FORBIDDEN", "Not allowed", "This print job belongs to another terminal.");
        }
        if (job.getStatus() != PrintJobStatus.FAILED) {
            throw ApiException.conflict("ILLEGAL_STATUS_TRANSITION", "Not allowed now",
                    "Only a failed print job can be retried; this one is " + job.getStatus().name().toLowerCase() + ".");
        }
        String error = job.getError();
        job.requeue();
        jobs.saveAndFlush(job);
        if (presence.connected(job.getTerminalId())) {
            push(job);
        }
        audit.record(AuditRecord.of(AuditAction.UPDATE, "PRINT_JOB", job.getId()).before(error == null ? Map.of("status", "FAILED")
                : Map.of("status", "FAILED", "error", error)).after(Map.of("status", job.getStatus().name())).reason("Print retried").build());
        return view(job, false);
    }

    // ------------------------------------------------------------------ agent side (ADR-009)

    /** 401 AGENT_UNAUTHORIZED for an unknown terminal, a wrong token or a deactivated terminal (one answer for all). */
    @Transactional(readOnly = true)
    public UUID authenticateAgent(UUID terminalId, String deviceToken) {
        return terminals.verifyDeviceToken(terminalId, deviceToken).map(TerminalService.TerminalInfo::id)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "AGENT_UNAUTHORIZED", "Device not accepted",
                        "This print agent is not accepted. Check the terminal id and device token, or register the terminal again."));
    }

    /** QUEUED and SENT jobs of the agent's terminal, oldest first, with their documents. */
    @Transactional(readOnly = true)
    public List<JobView> agentQueue(UUID terminalId) {
        return jobs.findByTerminalIdAndStatusInOrderByCreatedAtAsc(terminalId, EnumSet.of(PrintJobStatus.QUEUED, PrintJobStatus.SENT))
                .stream().map(j -> view(j, true)).toList();
    }

    /**
     * The agent's report. Idempotent: PRINTED again changes nothing, and a PRINTED job is never set back to FAILED. A
     * job of another terminal is 403 and nothing changes.
     */
    @Transactional
    public JobView ack(UUID jobId, UUID agentTerminalId, String status, String error) {
        PrintJob job = jobs.findByIdForUpdate(jobId).orElseThrow(() -> ApiException.notFound("This print job"));
        if (!job.getTerminalId().equals(agentTerminalId)) {
            throw ApiException.forbidden("FORBIDDEN", "Not allowed", "This print job belongs to another terminal.");
        }
        if ("FAILED".equals(status) && (error == null || error.isBlank())) {
            throw ApiException.validation("error", "Say why the receipt did not print");
        }
        if (job.getStatus() == PrintJobStatus.PRINTED) {
            return view(job, false);
        }
        if ("PRINTED".equals(status)) {
            job.markPrinted(Instant.now(clock).truncatedTo(ChronoUnit.MICROS));
        } else if (job.getStatus() != PrintJobStatus.FAILED) {
            job.markFailed(error.trim());
            failed(job);
        }
        jobs.saveAndFlush(job);
        return view(job, false);
    }

    /** Pushes every QUEUED / SENT job of the terminal again (the agent reconnected); the agent skips ids it printed. */
    @Transactional
    public int deliverPending(UUID terminalId) {
        List<PrintJob> pending = jobs.findByTerminalIdAndStatusInOrderByCreatedAtAsc(terminalId, EnumSet.of(PrintJobStatus.QUEUED, PrintJobStatus.SENT));
        pending.forEach(this::push);
        jobs.flush();
        return pending.size();
    }

    /**
     * SENT jobs unanswered for 60 s become FAILED; QUEUED jobs waiting 60 s become FAILED when no agent is connected (or
     * are pushed when one is). Run every 10 s by the scheduler; tests call it after moving the clock. Returns how many failed.
     */
    @Transactional
    public int failStuck() {
        int failed = 0;
        for (PrintJob job : jobs.findStuck(Instant.now(clock).minus(STUCK_AFTER))) {
            if (job.getStatus() == PrintJobStatus.QUEUED && presence.connected(job.getTerminalId())) {
                push(job);
                continue;
            }
            job.markFailed(job.getStatus() == PrintJobStatus.SENT ? "The print agent did not answer within 60 seconds"
                    : "No print agent connected");
            failed(job);
            failed++;
        }
        jobs.flush();
        return failed;
    }

    // ------------------------------------------------------------------ helpers

    private void push(PrintJob job) {
        job.markSent(Instant.now(clock).truncatedTo(ChronoUnit.MICROS));
        events.publish(PRINT_TOPIC + job.getTerminalId(), "PRINT_JOB", eventData(view(job, true)));
    }

    private void failed(PrintJob job) {
        log.warn("Print job {} for terminal {} failed: {}", job.getId(), job.getTerminalId(), job.getError());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("jobId", job.getId());
        data.put("terminalId", job.getTerminalId());
        data.put("terminalName", terminalName(job.getTerminalId()));
        data.put("error", job.getError());
        events.publish(ALERTS_TOPIC, "PRINT_FAILED", data);
    }

    private String terminalName(UUID terminalId) {
        return terminals.info(terminalId).map(TerminalService.TerminalInfo::name).orElse("");
    }

    JobView view(PrintJob j, boolean withDocument) {
        return new JobView(j.getId(), j.getTerminalId(), terminalName(j.getTerminalId()), j.getType().name(), j.getStatus().name(),
                j.getAttempts(), j.getError(), withDocument ? json.convertValue(j.getPayload(), ReceiptDocument.class) : null,
                j.getCreatedAt(), j.getSentAt(), j.getPrintedAt());
    }

    /** The PRINT_JOB event data, the same shape as the contract PrintJob (times as ISO strings). */
    private Map<String, Object> eventData(JobView v) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", v.id());
        data.put("terminalId", v.terminalId());
        data.put("terminalName", v.terminalName());
        data.put("type", v.type());
        data.put("status", v.status());
        data.put("attempts", v.attempts());
        data.put("document", v.document());
        data.put("createdAt", v.createdAt() == null ? null : v.createdAt().toString());
        data.put("sentAt", v.sentAt() == null ? null : v.sentAt().toString());
        return data;
    }
}
