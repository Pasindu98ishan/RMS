package com.santhula.rms.printing.api;

import com.santhula.rms.api.generated.api.PrintingApi;
import com.santhula.rms.api.generated.model.AckPrintJobRequest;
import com.santhula.rms.api.generated.model.PrintJob;
import com.santhula.rms.api.generated.model.PrintJobStatus;
import com.santhula.rms.api.generated.model.PrintJobType;
import com.santhula.rms.api.generated.model.ReceiptAlign;
import com.santhula.rms.api.generated.model.ReceiptDocument;
import com.santhula.rms.api.generated.model.ReceiptElement;
import com.santhula.rms.api.generated.model.ReceiptElementType;
import com.santhula.rms.printing.service.PrintQueueService;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RestController;

/**
 * Printing API (docs/api/paths/printing.yaml, M1.3). POS / admin users use a bearer token; the print agent's two
 * operations (ack, its queue) have none and prove the terminal with X-Terminal-Id + X-Device-Token (ADR-009).
 */
@RestController
public class PrintingController implements PrintingApi {

    private final PrintQueueService queue;

    public PrintingController(PrintQueueService queue) {
        this.queue = queue;
    }

    @Override
    @PreAuthorize("hasAuthority('TERMINAL_MANAGE')")
    public ResponseEntity<PrintJob> createTestPrint(UUID terminalId) {
        return ResponseEntity.status(HttpStatus.CREATED).body(job(queue.testPrint(terminalId)));
    }

    @Override
    @PreAuthorize("hasAnyAuthority('ORDER_VIEW','BILL_REPRINT')")
    public ResponseEntity<List<PrintJob>> listPrintJobs(PrintJobStatus status, UUID terminalId, Integer size) {
        return ResponseEntity.ok(queue.list(terminalId, status == null ? null : status.getValue(), size == null ? 50 : size)
                .stream().map(PrintingController::job).toList());
    }

    @Override
    @PreAuthorize("hasAnyAuthority('TERMINAL_MANAGE','BILL_REPRINT')")
    public ResponseEntity<PrintJob> getPrintJob(UUID jobId) {
        return ResponseEntity.ok(job(queue.get(jobId)));
    }

    @Override
    @PreAuthorize("hasAuthority('BILL_REPRINT')")
    public ResponseEntity<PrintJob> retryPrintJob(UUID jobId) {
        return ResponseEntity.ok(job(queue.retry(jobId)));
    }

    @Override
    @PreAuthorize("permitAll()")
    public ResponseEntity<PrintJob> ackPrintJob(UUID jobId, UUID xTerminalId, String xDeviceToken, AckPrintJobRequest req) {
        UUID terminal = queue.authenticateAgent(xTerminalId, xDeviceToken);
        return ResponseEntity.ok(job(queue.ack(jobId, terminal, req.getStatus().getValue(), req.getError())));
    }

    @Override
    @PreAuthorize("permitAll()")
    public ResponseEntity<List<PrintJob>> listAgentPrintJobs(UUID xTerminalId, String xDeviceToken) {
        UUID terminal = queue.authenticateAgent(xTerminalId, xDeviceToken);
        return ResponseEntity.ok(queue.agentQueue(terminal).stream().map(PrintingController::job).toList());
    }

    // ------------------------------------------------------------------ mapping

    private static PrintJob job(PrintQueueService.JobView v) {
        PrintJob dto = new PrintJob(v.id(), v.terminalId(), v.terminalName(), PrintJobType.fromValue(v.type()),
                PrintJobStatus.fromValue(v.status()), v.attempts(), utc(v.createdAt()))
                .error(v.error()).sentAt(utc(v.sentAt())).printedAt(utc(v.printedAt()));
        if (v.document() != null) {
            dto.document(new ReceiptDocument(v.document().version(), v.document().width(),
                    v.document().elements().stream().map(PrintingController::element).toList()));
        }
        return dto;
    }

    private static ReceiptElement element(com.santhula.rms.printing.service.ReceiptDocument.Element e) {
        ReceiptElement dto = new ReceiptElement(ReceiptElementType.fromValue(e.type()))
                .text(e.text()).left(e.left()).right(e.right()).bold(e.bold()).large(e.large()).lines(e.lines());
        dto.setChar(e.ruleChar());
        if (e.align() != null) {
            dto.align(ReceiptAlign.fromValue(e.align()));
        }
        return dto;
    }

    private static OffsetDateTime utc(Instant i) {
        return i == null ? null : i.atOffset(ZoneOffset.UTC);
    }
}
