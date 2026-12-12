package com.santhula.rms.kitchen.api;

import com.santhula.rms.api.generated.api.KitchenApi;
import com.santhula.rms.api.generated.model.KitchenHeartbeat;
import com.santhula.rms.api.generated.model.KitchenKot;
import com.santhula.rms.api.generated.model.KitchenKotLine;
import com.santhula.rms.api.generated.model.KotStatus;
import com.santhula.rms.api.generated.model.OrderType;
import com.santhula.rms.api.generated.model.ServiceMode;
import com.santhula.rms.api.generated.model.StationConnection;
import com.santhula.rms.api.generated.model.StationStatus;
import com.santhula.rms.api.generated.model.UpdateKotStatusRequest;
import com.santhula.rms.kitchen.service.KitchenBoardService;
import com.santhula.rms.kitchen.service.StationMonitorService;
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
 * Kitchen API (docs/api/paths/kitchen.yaml, M1.3). Every operation needs a terminal session (x-terminal: REQUIRED,
 * checked by the permission interceptor). The station scope (a Kitchen terminal sees only its own station) is in
 * {@link KitchenBoardService}.
 */
@RestController
public class KitchenController implements KitchenApi {

    private final KitchenBoardService board;
    private final StationMonitorService monitor;

    public KitchenController(KitchenBoardService board, StationMonitorService monitor) {
        this.board = board;
        this.monitor = monitor;
    }

    @Override
    @PreAuthorize("hasAnyAuthority('KDS_OPERATE','KDS_VIEW_ALL')")
    public ResponseEntity<List<KitchenKot>> listKots(UUID stationId, KotStatus status) {
        return ResponseEntity.ok(board.listOpen(stationId, status == null ? null : com.santhula.rms.kitchen.domain.KotStatus.valueOf(status.getValue()))
                .stream().map(KitchenController::kot).toList());
    }

    @Override
    @PreAuthorize("hasAnyAuthority('KDS_OPERATE','KDS_VIEW_ALL')")
    public ResponseEntity<List<KitchenKot>> listDoneKots(UUID stationId) {
        return ResponseEntity.ok(board.listDone(stationId).stream().map(KitchenController::kot).toList());
    }

    @Override
    @PreAuthorize("hasAnyAuthority('KDS_OPERATE','KDS_VIEW_ALL')")
    public ResponseEntity<KitchenKot> getKot(UUID kotId) {
        return ResponseEntity.ok(kot(board.get(kotId)));
    }

    @Override
    @PreAuthorize("hasAuthority('KDS_OPERATE')")
    public ResponseEntity<KitchenKot> updateKotStatus(UUID kotId, UpdateKotStatusRequest req) {
        return ResponseEntity.ok(kot(board.step(kotId, com.santhula.rms.kitchen.domain.KotStatus.valueOf(req.getStatus().getValue()))));
    }

    @Override
    @PreAuthorize("hasAuthority('KDS_OPERATE')")
    public ResponseEntity<KitchenKot> undoKotStatus(UUID kotId) {
        return ResponseEntity.ok(kot(board.undo(kotId)));
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_CREATE')")
    public ResponseEntity<KitchenKot> resendKot(UUID kotId) {
        return ResponseEntity.status(HttpStatus.CREATED).body(kot(board.resend(kotId)));
    }

    @Override
    @PreAuthorize("hasAuthority('KDS_OPERATE')")
    public ResponseEntity<KitchenHeartbeat> kitchenHeartbeat() {
        StationMonitorService.Heartbeat h = monitor.heartbeat();
        return ResponseEntity.ok(new KitchenHeartbeat(h.stationId(), utc(h.serverTime()), h.intervalSeconds(), h.offlineAfterSeconds()));
    }

    @Override
    @PreAuthorize("hasAnyAuthority('ORDER_VIEW','KDS_VIEW_ALL')")
    public ResponseEntity<List<StationStatus>> getStationStatuses() {
        return ResponseEntity.ok(monitor.statuses().stream().map(s -> {
            StationStatus dto = new StationStatus(s.stationId(), s.stationNumber(), s.stationName(), s.active(),
                    StationConnection.fromValue(s.connection()));
            return s.lastHeartbeatAt() == null ? dto : dto.lastHeartbeatAt(utc(s.lastHeartbeatAt()));
        }).toList());
    }

    // ------------------------------------------------------------------ mapping

    private static KitchenKot kot(KitchenBoardService.KotView v) {
        KitchenKot dto = new KitchenKot(v.id(), v.kotNo(), v.orderId(), v.orderNo(), OrderType.fromValue(v.orderType()),
                KotStatus.fromValue(v.status().name()), v.resent(), v.stationId(), v.stationName(), v.targetPrepMinutes(), utc(v.sentAt()),
                v.otherKitchens(), v.lines().stream().map(KitchenController::line).toList(), v.version());
        if (v.serviceMode() != null) {
            dto.serviceMode(ServiceMode.fromValue(v.serviceMode()));
        }
        return dto.tableNumber(v.tableNumber()).customerName(v.customerName()).tokenNo(v.tokenNo()).orderingPointName(v.orderingPointName())
                .preparingAt(utc(v.preparingAt())).readyAt(utc(v.readyAt())).handedOverAt(utc(v.handedOverAt())).prepSeconds(v.prepSeconds())
                .otherKitchenNames(v.otherKitchenNames()).undoUntil(utc(v.undoUntil()));
    }

    private static KitchenKotLine line(KitchenBoardService.LineView l) {
        return new KitchenKotLine(l.orderLineId(), l.name(), l.qty().intValue(), l.cancelled()).modifierNames(l.modifierNames()).note(l.note());
    }

    private static OffsetDateTime utc(Instant i) {
        return i == null ? null : i.atOffset(ZoneOffset.UTC);
    }
}
